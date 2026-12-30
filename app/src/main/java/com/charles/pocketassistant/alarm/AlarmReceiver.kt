package com.charles.pocketassistant.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.charles.pocketassistant.data.db.PocketAssistantDatabase
import com.charles.pocketassistant.di.AppModule
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Receives the exact-alarm broadcast from [AlarmScheduler]
 * and hands off to [AlarmRingService], which owns sound, vibration and the
 * notification actions.
 *
 * The receiver itself does no heavy work: it loads the task from Room and starts
 * the foreground service. On Android 12+, receiving an exact-alarm broadcast is
 * one of the allowed exemptions for starting a foreground service from the
 * background, so this is the safe place to cross the boundary.
 */
@OptIn(DelicateCoroutinesApi::class)
class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val taskId = intent.getStringExtra(EXTRA_TASK_ID)
        if (taskId.isNullOrBlank()) {
            Log.w(TAG, "Alarm broadcast without task id, ignoring")
            return
        }
        Log.i(TAG, "Alarm fired for task $taskId")
        val appContext = context.applicationContext
        val pending = goAsync()
        GlobalScope.launch {
            try {
                val task = withContext(Dispatchers.IO) {
                    AppModule.instance(appContext).taskDao().getById(taskId)
                }
                if (task == null || task.isDone) {
                    Log.i(TAG, "Task $taskId missing or done, skipping alarm")
                    return@launch
                }
                // Round-3b defect 2: a recurring alarm that just fired must
                // re-arm its next occurrence BEFORE ringing, computed from the
                // unchanged recurrenceAnchor (row never mutated here). Without
                // this, dismissing an annual alarm loses next year until a
                // reboot. The task row itself is untouched — dueAtLocal only
                // advances on completion (repository behaviour).
                val next = withContext(Dispatchers.IO) {
                    AlarmScheduler.nextOccurrenceFromAnchor(task, afterMillis = System.currentTimeMillis())
                }
                if (next != null) {
                    AlarmScheduler.scheduleOccurrence(appContext, task, next)
                    Log.i(TAG, "Task $taskId is recurring; armed next occurrence at $next")
                }
                AlarmRingService.start(appContext, task.id, task.title)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start alarm ring service", e)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val TAG = "AlarmReceiver"
        const val EXTRA_TASK_ID = "task_id"
        const val EXTRA_TITLE = "title"
    }
}
