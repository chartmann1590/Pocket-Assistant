package com.charles.pocketassistant.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.charles.pocketassistant.data.datastore.SettingsStore
import com.charles.pocketassistant.data.db.PocketAssistantDatabase
import com.charles.pocketassistant.di.AppModule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Round 3: handles the Dismiss and Snooze actions from the alarm
 * notification and the full-screen alarm activity.
 *
 * Semantics (per round 3 requirements):
 * - **Dismiss** stops the sound/vibration and cancels the alarm notification.
 *   It does NOT complete or delete the task. The task stays open; its
 *   recurring next-occurrence alarm (if any) is unaffected.
 * - **Snooze** stops the sound/vibration and reschedules the alarm
 *   [SettingsStore.alarmSnoozeMinutes] from now. The snooze time is written
 *   to `snoozedUntilMillis`; the alarm scheduler reads it.
 *
 * Neither action mutates `dueAtLocal`, `recurrenceAnchor`, or `isDone`.
 */
class AlarmActionReceiver : BroadcastReceiver() {

    companion object {
        const val TAG = "AlarmAction"
        const val EXTRA_TASK_ID = "task_id"
        const val EXTRA_SNOOZE = "snooze"

        /**
         * Build the broadcast Intent for a Snooze or Dismiss action.
         *
         * Round 14: shared by [AlarmActivity] and the overlay controller so
         * both paths send byte-identical intents to this receiver.
         *
         * @param context any Context (activity or application).
         * @param taskId the task id to act on.
         * @param snooze true for Snooze, false for Dismiss.
         * @return an Intent targeting [AlarmActionReceiver] with the required
         *   extras set. The caller is responsible for sending it
         *   (sendBroadcast).
         */
        fun actionIntent(context: Context, taskId: String, snooze: Boolean): Intent {
            return Intent(context, AlarmActionReceiver::class.java).apply {
                putExtra(EXTRA_TASK_ID, taskId)
                putExtra(EXTRA_SNOOZE, snooze)
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val taskId = intent.getStringExtra(EXTRA_TASK_ID)
        val snooze = intent.getBooleanExtra(EXTRA_SNOOZE, false)

        if (taskId.isNullOrBlank()) {
            Log.w(TAG, "Action received without task id; ignoring")
            return
        }

        Log.i(TAG, "Received ${if (snooze) "Snooze" else "Dismiss"} for task $taskId")

        // Stop any ringing service immediately.
        context.stopService(Intent(context, AlarmRingService::class.java))

        val appContext = context.applicationContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            val db = AppModule.instance(appContext)
            val taskDao = db.taskDao()
            val task = taskDao.getById(taskId)

            if (task == null) {
                Log.w(TAG, "Task $taskId not found for action; nothing to do")
                return@launch
            }

            if (snooze) {
                val settings = SettingsStore(appContext)
                val snoozeMinutes = settings.alarmSnoozeMinutes()
                val snoozedUntil = System.currentTimeMillis() + snoozeMinutes * 60L * 1000L

                taskDao.setSnoozedUntil(taskId, snoozedUntil)
                Log.i(TAG, "Task $taskId snoozed until $snoozedUntil ($snoozeMinutes min)")

                // Re-schedule the alarm for the snooze time. The task copy
                // carries the fresh snooze marker so the scheduler's
                // effective-fire-time logic picks the snooze time.
                AlarmScheduler.scheduleSnooze(
                    appContext,
                    task.copy(snoozedUntilMillis = snoozedUntil),
                    snoozedUntil
                )
            } else {
                // Dismiss: clear the snooze marker so a future alarm for this
                // task (if recurring) fires normally, but do NOT complete or
                // delete the task.
                taskDao.setSnoozedUntil(taskId, null)
                Log.i(TAG, "Task $taskId dismissed (not completed, not deleted)")
            }
        }
    }
}