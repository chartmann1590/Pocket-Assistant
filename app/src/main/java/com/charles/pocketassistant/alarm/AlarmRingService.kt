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
import androidx.core.app.NotificationManagerCompat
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
                // Round-3b defect 8: FGS start can fail in rare
                // background-restriction cases. Do NOT just log — post the
                // fallback heads-up notification WITH Dismiss/Snooze actions
                // so the user can still act, and launch the lock-screen
                // activity as a best effort. Round-3c defect E: the activity
                // no longer plays its own sound, so this fallback shows the
                // prompt + actionable notification only (no sound path).
                Log.e(TAG, "Failed to start alarm service; posting fallback notification", e)
                postFallbackNotification(context, taskId, title)
                try {
                    val fsIntent = Intent(context, AlarmActivity::class.java).apply {
                        putExtra(AlarmReceiver.EXTRA_TASK_ID, taskId)
                        putExtra(AlarmReceiver.EXTRA_TITLE, title)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(fsIntent)
                } catch (e2: Exception) {
                    Log.w(TAG, "Could not start alarm activity as fallback", e2)
                }
            }
        }

        /**
         * Round-3b defect 8: fallback notification with the same actions when
         * the foreground service could not start. Not ongoing, so the user
         * can dismiss it; actions still route through [AlarmActionReceiver].
         */
        private fun postFallbackNotification(context: Context, taskId: String, title: String) {
            try {
                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val channel = NotificationChannel(
                        CHANNEL_ID,
                        context.getString(R.string.alarm_channel_name),
                        NotificationManager.IMPORTANCE_HIGH
                    ).apply { description = context.getString(R.string.alarm_channel_description) }
                    manager.createNotificationChannel(channel)
                }
                val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_popup_reminder)
                    .setContentTitle(context.getString(R.string.alarm_notification_title, title))
                    .setContentText(context.getString(R.string.alarm_notification_body))
                    .setPriority(NotificationCompat.PRIORITY_MAX)
                    .setCategory(NotificationCompat.CATEGORY_ALARM)
                    .setAutoCancel(true)
                    .addAction(0, context.getString(R.string.alarm_action_snooze), actionIntent(context, taskId, snooze = true))
                    .addAction(0, context.getString(R.string.alarm_action_dismiss), actionIntent(context, taskId, snooze = false))
                    .build()
                manager.notify(NOTIFICATION_ID_BASE + taskId.hashCode(), notification)
            } catch (e: Exception) {
                Log.e(TAG, "Fallback notification failed", e)
            }
        }

        /** PendingIntent used by the Dismiss and Snooze notification actions. */
        fun actionIntent(context: Context, taskId: String, snooze: Boolean): PendingIntent {
            // Round-3b defect 6: unique data URI per task+action so two tasks
            // can never share an action PendingIntent (extras are not part of
            // identity); full 32-bit hash as request code.
            val action = if (snooze) "snooze" else "dismiss"
            val intent = Intent(context, AlarmActionReceiver::class.java).apply {
                data = android.net.Uri.parse("pocketassistant://alarm/$action/${android.net.Uri.encode(taskId)}")
                putExtra(AlarmActionReceiver.EXTRA_TASK_ID, taskId)
                putExtra(AlarmActionReceiver.EXTRA_SNOOZE, snooze)
            }
            val requestCode = taskId.hashCode() xor (if (snooze) 0x515A0000.toInt() else 0x333C0000.toInt())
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
        val newTaskId = intent.getStringExtra(AlarmReceiver.EXTRA_TASK_ID) ?: ""
        val newTitle = intent.getStringExtra(AlarmReceiver.EXTRA_TITLE) ?: getString(R.string.app_name)

        // Round-3b defect 8: if a second alarm starts while this service is
        // still ringing for a DIFFERENT task, stop the old ring cleanly first
        // (sound/vibration/auto-stop) so only the newest alarm sounds.
        if (taskId.isNotBlank() && taskId != newTaskId && (player != null || autoStopJob?.isActive == true)) {
            Log.i(TAG, "Replacing active ring for task $taskId with new ring for task $newTaskId; stopping old sound first")
            stopRinging()
        }

        taskId = newTaskId
        title = newTitle

        val notification = buildRingNotification()
        // Round-3b defect 6: full 32-bit hash (not a 0xFFF mask) so two tasks
        // can never collide on the foreground notification id.
        startForeground(NOTIFICATION_ID_BASE + taskId.hashCode(), notification)

        // Round 11: when notifications are disabled the ring notification
        // cannot be delivered (no heads-up, no full-screen intent UI) — the
        // user only hears the alarm with no visible way to act. Decide the
        // presentation up front and, when nothing can present, launch
        // AlarmActivity directly. Same intent shape as the FSI PendingIntent
        // (data pocketalarm://alarm/<taskId> + extras + NEW_TASK), so
        // onNewIntent replaces a task already on screen instead of stacking.
        val notificationsEnabled = NotificationManagerCompat.from(this).areNotificationsEnabled()
        val channelImportance = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java)
                .getNotificationChannel(CHANNEL_ID)?.importance ?: NotificationManager.IMPORTANCE_HIGH
        } else {
            NotificationManager.IMPORTANCE_HIGH
        }
        val fullScreenAllowed = AlarmActivity.canShowFullScreen(this)
        // Round-14: check overlay permission for the notification-denied path.
        val canDrawOverlays = android.provider.Settings.canDrawOverlays(this)
        val plan = AlarmPresentation.decide(notificationsEnabled, channelImportance, fullScreenAllowed, canDrawOverlays)
        when (plan) {
            AlarmPresentation.Plan.OVERLAY -> {
                Log.w(TAG, "Notifications disabled for task $taskId; showing overlay (Route B)")
                AlarmOverlayController.show(this, taskId, title)
            }
            AlarmPresentation.Plan.DIRECT_ACTIVITY -> {
                Log.w(TAG, "Notifications disabled for task $taskId; launching alarm activity directly (no notification UI possible)")
                try {
                    val directIntent = Intent(this, AlarmActivity::class.java).apply {
                        data = android.net.Uri.parse("pocketalarm://alarm/$taskId")
                        putExtra(AlarmReceiver.EXTRA_TASK_ID, taskId)
                        putExtra(AlarmReceiver.EXTRA_TITLE, title)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(directIntent)
                } catch (e: Exception) {
                    // Best effort — the ring (sound/vibration) keeps going either way.
                    Log.e(TAG, "Direct alarm activity launch failed for task $taskId", e)
                }
            }
            else -> { /* FULL_SCREEN_NOTIFICATION and HEADS_UP_NOTIFICATION: notification handles UI */ }
        }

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
            // Round-3c defect F.2: make the start idempotent — stop any
            // player still running before creating a new one. The re-fire
            // check in onStartCommand only covers a DIFFERENT task; a re-fire
            // of the same task would otherwise stack a second MediaPlayer.
            player?.let {
                try { it.stop(); it.release() } catch (_: Exception) {}
            }
            player = null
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
            // Round-3c defect F.2: idempotent start — cancel any waveform
            // already running before starting the new one (same-task re-fire).
            vibrator?.cancel()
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
        // Round-3c defect F.2: cancel any previous auto-stop job before
        // replacing it. Old code just reassigned autoStopJob, so a stale
        // timer from an earlier ring could fire during the new ring and kill
        // it early.
        autoStopJob?.cancel()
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

        // Round-3c defect F.3: unique data URI so tapping the notification
        // always routes to THIS task's alarm even if two request codes collide.
        val contentIntent = PendingIntent.getActivity(
            this,
            // Round-3b defect 6: full 32-bit hash, not a 0xFFF mask.
            2000 + taskId.hashCode(),
            Intent(this, MainActivity::class.java).apply {
                data = android.net.Uri.parse("pocketalarm://task/$taskId")
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val dismissIntent = actionIntent(this, taskId, snooze = false)
        val snoozeIntent = actionIntent(this, taskId, snooze = true)

        // Round-3c defect A: full-screen intent ONLY when the user may actually
        // show it. On API 34+ check canUseFullScreenIntent(); below 34 the
        // permission is install-time. The system permission already lets the user
        // turn full-screen intents off, so no additional app preference is needed.
        val fullScreenAllowed = AlarmActivity.canShowFullScreen(this)
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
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
        // Round-3c defect F.3: give the full-screen intent a unique data URI
        // per task so distinct alarms never collapse onto each other's
        // PendingIntent (request codes are Ints and can collide across tasks).
        if (fullScreenAllowed) {
            val fullScreenIntent = PendingIntent.getActivity(
                this,
                taskId.hashCode() xor 0x7A110000.toInt(),
                Intent(this, AlarmActivity::class.java).apply {
                    data = android.net.Uri.parse("pocketalarm://alarm/$taskId")
                    putExtra(AlarmReceiver.EXTRA_TASK_ID, taskId)
                    putExtra(AlarmReceiver.EXTRA_TITLE, title)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.setFullScreenIntent(fullScreenIntent, true)
        } else {
            Log.i(TAG, "Full-screen intent denied for task $taskId; using heads-up notification with actions")
        }
        return builder.build()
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

        // Round-14: hide the overlay if it was shown.
        AlarmOverlayController.hide(this)

        Log.i(TAG, "Alarm stopped for task $taskId")
    }
}