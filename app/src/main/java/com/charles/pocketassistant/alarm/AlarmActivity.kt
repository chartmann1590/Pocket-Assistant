package com.charles.pocketassistant.alarm

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.app.NotificationManagerCompat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.res.stringResource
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
 * Round-3c defect E: this activity no longer plays sound or vibration
 * itself. [AlarmRingService] is the single owner of the ring (sound,
 * vibration, auto-stop) and starts before this activity is launched, so the
 * old activity-local player only ever double-rang. The activity draws the
 * prompt and handles the buttons; it finishes as soon as the user acts.
 *
 * A second alarm firing while this screen is showing arrives via
 * [onNewIntent] (launchMode singleInstance + FLAG_ACTIVITY_NEW_TASK) and
 * replaces the displayed task instead of being dropped.
 *
 * Shows over the lock screen: on API 27+ via
 * [ComponentActivity.setShowWhenLocked] / [ComponentActivity.setTurnScreenOn];
 * below that, via the legacy FLAG_SHOW_WHEN_LOCKED / FLAG_TURN_SCREEN_ON /
 * FLAG_KEEP_SCREEN_ON window flags (minSdk 26).
 */
class AlarmActivity : ComponentActivity() {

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

    private var taskId: String = ""
    private var title: String = ""
    private val dueTextState = mutableStateOf("")

    @OptIn(DelicateCoroutinesApi::class)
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

        readIntent()

        if (taskId.isBlank()) {
            Log.w(TAG, "AlarmActivity launched without task id; finishing")
            finish()
            return
        }

        // Round 16: the overlay route owns the presentation. When notifications
        // are denied AND the overlay permission is granted, the ring service
        // shows the alarm overlay; the scheduler's second (activity) alarm is a
        // redundant last-resort launch. Drawing here as well caused the
        // double-alarm bug — two presentations at once, and after the overlay's
        // snooze/dismiss this activity stayed on screen while the service
        // stopped. Finish immediately so only the overlay is ever shown.
        // Shared decision helper lives in AlarmPresentation so service and
        // activity can never diverge.
        val notificationsEnabled =
            NotificationManagerCompat.from(this).areNotificationsEnabled()
        val canDrawOverlays = Settings.canDrawOverlays(this)
        if (AlarmPresentation.shouldFinishForOverlayRoute(notificationsEnabled, canDrawOverlays)) {
            Log.i(
                TAG,
                "Overlay route active (notifications denied, overlay granted); " +
                    "finishing activity so only the overlay presents"
            )
            finish()
            return
        }

        loadDueText()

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
    }

    /**
     * Round-3c defect E: a second alarm firing while this screen is already
     * up. The activity is singleInstance, so the system delivers the new
     * intent here instead of starting a second copy. Swap the displayed task
     * and reload its due text; the ring service has already stopped the old
     * sound and started the new ring by the time this runs.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val newTaskId = intent.getStringExtra(EXTRA_TASK_ID) ?: ""
        if (newTaskId.isBlank()) {
            Log.w(TAG, "AlarmActivity onNewIntent without task id; ignoring")
            return
        }
        Log.i(TAG, "Alarm screen replacing task $taskId with $newTaskId")
        taskId = newTaskId
        title = intent.getStringExtra(EXTRA_TITLE) ?: getString(com.charles.pocketassistant.R.string.app_name)
        loadDueText()
    }

    private fun readIntent() {
        taskId = intent.getStringExtra(EXTRA_TASK_ID) ?: ""
        title = intent.getStringExtra(EXTRA_TITLE) ?: getString(com.charles.pocketassistant.R.string.app_name)
    }

    @OptIn(DelicateCoroutinesApi::class)
    private fun loadDueText() {
        dueTextState.value = ""
        val currentTaskId = taskId
        GlobalScope.launch(Dispatchers.Main) {
            val dueText = withContext(Dispatchers.IO) { dueTextFor(currentTaskId) }
            // Only apply if the user hasn't already replaced the task again.
            if (currentTaskId == taskId) {
                dueTextState.value = dueText
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Keep the screen on while the alarm screen is visible.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun act(snooze: Boolean) {
        Log.i(TAG, "Alarm screen action: ${if (snooze) "Snooze" else "Dismiss"} for task $taskId")
        // Route through the same receiver logic as the notification actions;
        // the ring service owns stopping the sound, so nothing to stop here.
        // Round 14: use the shared helper so the overlay and activity paths
        // send byte-identical intents.
        val action = AlarmActionReceiver.actionIntent(this, taskId, snooze)
        sendBroadcast(action)
        finish()
    }

    private suspend fun dueTextFor(taskId: String): String {
        return try {
            val db: PocketAssistantDatabase = AppModule.instance(applicationContext)
            val task: TaskEntity? = db.taskDao().getById(taskId)
            task?.let {
                val due = it.dueAt
                if (due != null && due > 0) {
                    // Format in the task's own time zone (the zone the user
                    // picked in the task editor), not the device's current one.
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
                text = stringResource(com.charles.pocketassistant.R.string.alarm_due_prefix, dueText),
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
                    text = stringResource(com.charles.pocketassistant.R.string.alarm_action_snooze),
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
                    text = stringResource(com.charles.pocketassistant.R.string.alarm_action_dismiss),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = stringResource(com.charles.pocketassistant.R.string.alarm_screen_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}