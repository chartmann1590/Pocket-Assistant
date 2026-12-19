package com.charles.pocketassistant.alarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.charles.pocketassistant.R
import com.charles.pocketassistant.data.datastore.SettingsStore
import com.charles.pocketassistant.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Round 3: the alarm sound + vibration service.
 *
 * Launched from [AlarmReceiver] the moment an exact alarm fires. Plays the
 * user's default alarm tone on the alarm stream (USAGE_ALARM — bypasses
 * silent mode and DND), vibrates on a repeating pattern, and shows a
 * heads-up notification. Safety auto-stop after [AUTO_STOP_MS] so a stuck
 * alarm never runs forever.
 *
 * Notification actions:
 * - **Dismiss** — stops sound/vibration; does NOT complete or delete the task.
 * - **Snooze** — stops sound/vibration and reschedules the alarm
 *   [SettingsStore.alarmSnoozeMinutes] later.
 *
 * The task's `dueAtLocal`, `recurrenceAnchor` and completion state are never
 * touched by dismiss or snooze — only the `snoozedUntilMillis` marker is
 * written, and the alarm scheduler reads it.
 */
class AlarmRingService : android.app.Service() {

    companion object {
        const val TAG = "AlarmRing"
        const val CHANNEL_ID = "task_alarm_ring"
        const val NOTIFICATION_ID_BASE = 9100

        /** Safety stop: no alarm rings longer than 5 minutes unattended. */
        const val AUTO_STOP_MS = 5L * 60L * 1000L

        fun start(context: Context, taskId: String, title: String) {
            val intent = Intent(context, AlarmRingService::class.java).apply {
                putExtra(AlarmReceiver.EXTRA_TASK_ID, taskId)
                putExtra(AlarmReceiver.EXTRA_TITLE, title)
            }
            try {
                context.startForegroundService(intent)
            } catch (e: Exception) {
                // FGS start can fail in rare background-restriction cases;
                // log and let the heads-up notification path cover the user.
                Log.e(TAG, "Failed to start alarm service", e)
            }
        }

        /** PendingIntent used by the Dismiss and Snooze notification actions. */
        fun actionIntent(context: Context, taskId: String, snooze: Boolean): PendingIntent {
            val intent = Intent(context, AlarmActionReceiver::class.java).apply {
                putExtra(AlarmActionReceiver.EXTRA_TASK_ID, taskId)
                putExtra(AlarmActionReceiver.EXTRA_SNOOZE, snooze)
            }
            // Deterministic identity: distinct request codes for dismiss vs snooze,
            // derived from the task id so repeated alarms replace old actions.
            val requestCode = (if (snooze) 1 else 0) * 100000 +
                (taskId.hashCode() and 0xFFFF)
            return PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var autoStopJob: Job? = null

    private var taskId: String = ""
    private var title: String = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        taskId = intent.getStringExtra(AlarmReceiver.EXTRA_TASK_ID) ?: ""
        title = intent.getStringExtra(AlarmReceiver.EXTRA_TITLE) ?: getString(R.string.app_name)

        val notification = buildRingNotification()
        startForeground(NOTIFICATION_ID_BASE + (taskId.hashCode() and 0xFFF), notification)

        startSoundAndVibration()
        scheduleAutoStop()

        Log.i(TAG, "Alarm ringing for task $taskId: $title")
        return START_NOT_STICKY
    }

    private fun startSoundAndVibration() {
        val settings = SettingsStore(this)
        scope.launch {
            val soundOn = settings.alarmSoundEnabled()
            val vibrateOn = settings.alarmVibrateEnabled()

            if (soundOn) {
                startAlarmTone()
            }
            if (vibrateOn) {
                startVibration()
            }
        }
    }

    private fun startAlarmTone() {
        try {
            // Use the system's default alarm sound via RingtoneManager so we
            // follow the user's own alarm tone choice, on the alarm stream
            // (USAGE_ALARM) — louder than media and bypasses silent mode.
            val alarmUri = RingtoneManager.getActualDefaultRingtoneUri(
                this, RingtoneManager.TYPE_ALARM
            ) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)

            val mp = MediaPlayer()
            mp.setDataSource(this, android.net.Uri.parse(alarmUri.toString()))

            val audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            mp.setAudioAttributes(audioAttributes)

            mp.isLooping = true
            mp.prepare()
            mp.start()
            player = mp
            Log.i(TAG, "Alarm tone started")
        } catch (e: Exception) {
            // A missing/broken tone must not kill the alarm — vibration still works.
            Log.w(TAG, "Alarm tone failed to start; falling back to vibration only", e)
        }
    }

    private fun startVibration() {
        try {
            vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }

            // Pattern: vibrate 500ms, pause 500ms — repeated until stopped.
            val pattern = longArrayOf(0, 500, 500)
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(VibrationEffect.createWaveform(pattern, 0), attrs)
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(pattern, 0)
            }
            Log.i(TAG, "Vibration started")
        } catch (e: Exception) {
            Log.w(TAG, "Vibration failed to start", e)
        }
    }

    private fun scheduleAutoStop() {
        autoStopJob = scope.launch {
            delay(AUTO_STOP_MS)
            Log.w(TAG, "Auto-stop after ${AUTO_STOP_MS}ms — stopping alarm")
            stopRinging()
            stopSelf()
        }
    }

    private fun buildRingNotification(): Notification {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.alarm_channel_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = getString(R.string.alarm_channel_description)
                enableVibration(true)
                setBypassDnd(true)
            }
            manager.createNotificationChannel(channel)
        }

        val contentIntent = PendingIntent.getActivity(
            this,
            2000 + (taskId.hashCode() and 0xFFF),
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val dismissIntent = actionIntent(this, taskId, snooze = false)
        val snoozeIntent = actionIntent(this, taskId, snooze = true)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(getString(R.string.alarm_notification_title, title))
            .setContentText(getString(R.string.alarm_notification_body))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setOngoing(true)
            .setAutoCancel(false)
            .setContentIntent(contentIntent)
            .addAction(0, getString(R.string.alarm_action_snooze), snoozeIntent)
            .addAction(0, getString(R.string.alarm_action_dismiss), dismissIntent)
            .build()
    }

    override fun onDestroy() {
        stopRinging()
        scope.cancel()
        super.onDestroy()
    }

    private fun stopRinging() {
        autoStopJob?.cancel()
        autoStopJob = null

        try {
            player?.stop()
            player?.release()
        } catch (e: Exception) {
            Log.w(TAG, "MediaPlayer stop error", e)
        }
        player = null

        try {
            vibrator?.cancel()
        } catch (e: Exception) {
            Log.w(TAG, "Vibrator cancel error", e)
        }
        vibrator = null

        Log.i(TAG, "Alarm stopped for task $taskId")
    }
}