package com.charles.pocketassistant.alarm

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.charles.pocketassistant.data.db.PocketAssistantDatabase
import com.charles.pocketassistant.data.db.entity.TaskEntity
import com.charles.pocketassistant.di.AppModule
import com.charles.pocketassistant.ui.theme.PocketAssistantTheme
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Round-3b defect 4: the real lock-screen alarm screen.
 *
 * Shown as the full-screen-intent target (when the USE_FULL_SCREEN_INTENT
 * permission is allowed) from [AlarmRingService]. Shows the task title and
 * its due time, and offers large Dismiss / Snooze buttons wired to the exact
 * same action logic as the notification actions ([AlarmActionReceiver]):
 *
 * - **Dismiss** stops ringing, clears the snooze marker, does NOT complete
 *   or delete the task, and leaves any next-occurrence alarm armed.
 * - **Snooze** stops ringing, writes `snoozedUntilMillis`, and re-arms the
 *   single alarm slot for the snooze time.
 *
 * The activity also plays sound/vibration itself, so it remains audible even
 * when the ring service failed to start (round-3b defect 8 fallback). It
 * finishes as soon as the user acts.
 *
 * Shows over the lock screen: on API 27+ via
 * [ComponentActivity.setShowWhenLocked] / [ComponentActivity.setTurnScreenOn];
 * below that, via the legacy FLAG_SHOW_WHEN_LOCKED / FLAG_TURN_SCREEN_ON /
 * FLAG_KEEP_SCREEN_ON window flags (minSdk 26).
 */
class AlarmActivity : ComponentActivity() {

    @OptIn(DelicateCoroutinesApi::class)

    companion object {
        const val TAG = "AlarmActivity"

        /** Intent extras shared with the ring service / receiver. */
        const val EXTRA_TASK_ID = AlarmReceiver.EXTRA_TASK_ID
        const val EXTRA_TITLE = AlarmReceiver.EXTRA_TITLE

        /**
         * True when this device may show the full-screen alarm UI directly.
         * On API 34+ the USE_FULL_SCREEN_INTENT permission is user-grantable
         * and may be denied (then the ring notification falls back to a
         * heads-up notification with actions); below 34 the permission is
         * install-time, so the activity can always be used.
         */
        fun canShowFullScreen(context: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= 34) {
                val nm = context.getSystemService(NotificationManager::class.java)
                nm?.canUseFullScreenIntent() ?: false
            } else {
                true
            }
        }
    }

    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var taskId: String = ""
    private var title: String = ""
    private val dueTextState = mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Round-3b defect 4: show over the lock screen. API 27+ has the
        // ComponentActivity APIs; below that (minSdk 26) the legacy flags.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            )
        }

        taskId = intent.getStringExtra(EXTRA_TASK_ID) ?: ""
        title = intent.getStringExtra(EXTRA_TITLE) ?: getString(com.charles.pocketassistant.R.string.app_name)

        if (taskId.isBlank()) {
            Log.w(TAG, "AlarmActivity launched without task id; finishing")
            finish()
            return
        }

        startSoundAndVibration()

        setContent {
            PocketAssistantTheme {
                AlarmScreen(
                    title = title,
                    dueText = dueTextState.value,
                    onDismiss = { act(false) },
                    onSnooze = { act(true) }
                )
            }
        }

        // Resolve the due text off the main thread once the row is loaded.
        GlobalScope.launch(Dispatchers.Main) {
            val dueText = withContext(Dispatchers.IO) { dueTextFor(taskId) }
            // Recompose with the resolved text via a simple state holder.
            dueTextState.value = dueText
        }
    }

    override fun onResume() {
        super.onResume()
        // Keep the screen on while the alarm screen is visible.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onPause() {
        super.onPause()
        // User left the screen (e.g. went home): stop ringing so the alarm
        // does not keep sounding in the background from the activity. The
        // ring service keeps its own sound path; this only stops the
        // activity-local player.
        stopLocalSound()
    }

    private fun act(snooze: Boolean) {
        Log.i(TAG, "Alarm screen action: ${if (snooze) "Snooze" else "Dismiss"} for task $taskId")
        stopLocalSound()
        // Route through the same receiver logic as the notification actions.
        val action = Intent(this, AlarmActionReceiver::class.java).apply {
            putExtra(AlarmActionReceiver.EXTRA_TASK_ID, taskId)
            putExtra(AlarmActionReceiver.EXTRA_SNOOZE, snooze)
        }
        sendBroadcast(action)
        finish()
    }

    @OptIn(DelicateCoroutinesApi::class)
    private fun startSoundAndVibration() {
        GlobalScope.launch(Dispatchers.IO) {
            try {
                val settings = com.charles.pocketassistant.data.datastore.SettingsStore(
                    applicationContext
                )
                val soundOn = settings.alarmSoundEnabled()
                val vibrateOn = settings.alarmVibrateEnabled()
                withContext(Dispatchers.Main) {
                    if (soundOn) startAlarmTone()
                    if (vibrateOn) startVibration()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Sound/vibration setup failed", e)
            }
        }
    }

    private fun startAlarmTone() {
        try {
            val alarmUri = RingtoneManager.getActualDefaultRingtoneUri(
                this, RingtoneManager.TYPE_ALARM
            ) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            val mp = MediaPlayer()
            mp.setDataSource(this, alarmUri)
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            mp.setAudioAttributes(attrs)
            mp.isLooping = true
            mp.prepare()
            mp.start()
            player = mp
            Log.i(TAG, "AlarmActivity tone started")
        } catch (e: Exception) {
            Log.w(TAG, "AlarmActivity tone failed to start", e)
        }
    }

    private fun startVibration() {
        try {
            vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(VibratorManager::class.java))?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Vibrator::class.java)
            }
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
            Log.i(TAG, "AlarmActivity vibration started")
        } catch (e: Exception) {
            Log.w(TAG, "AlarmActivity vibration failed to start", e)
        }
    }

    private fun stopLocalSound() {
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
    }

    override fun onDestroy() {
        stopLocalSound()
        super.onDestroy()
    }

    private suspend fun dueTextFor(taskId: String): String {
        return try {
            val db: PocketAssistantDatabase = AppModule.instance(applicationContext)
            val task: TaskEntity? = db.taskDao().getById(taskId)
            task?.let {
                val due = it.dueAt
                if (due != null && due > 0) {
                    com.charles.pocketassistant.data.recurrence.RecurrenceEngine
                        .millisToLocalString(due, it.timeZone)
                } else ""
            } ?: ""
        } catch (e: Exception) {
            Log.w(TAG, "Could not load due text for task $taskId", e)
            ""
        }
    }
}

@Composable
private fun AlarmScreen(
    title: String,
    dueText: String,
    onDismiss: () -> Unit,
    onSnooze: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.Outlined.Alarm,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(72.dp)
        )
        Spacer(Modifier.height(24.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )
        if (dueText.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Due $dueText",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
        Spacer(Modifier.height(40.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally)
        ) {
            Button(
                onClick = onSnooze,
                modifier = Modifier
                    .weight(1f)
                    .height(64.dp)
            ) {
                Text(
                    text = "Snooze",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier
                    .weight(1f)
                    .height(64.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.primary
                )
            ) {
                Text(
                    text = "Dismiss",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = "Snooze delays the alarm; dismiss silences it without completing the task.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}