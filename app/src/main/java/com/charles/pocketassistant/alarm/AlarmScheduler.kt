package com.charles.pocketassistant.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.charles.pocketassistant.data.datastore.SettingsStore
import com.charles.pocketassistant.data.db.PocketAssistantDatabase
import com.charles.pocketassistant.di.AppModule
import com.charles.pocketassistant.data.db.entity.TaskEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Round 3: schedules and cancels the exact alarms that fire
 * [AlarmReceiver]. One alarm per open task with a due time, identity
 * derived from the task id so reschedules are idempotent.
 *
 * Scheduling rules:
 * - Exact alarms when `canScheduleExactAlarms()` (or pre-S); otherwise
 *   `setAndAllowWhileIdle` inexact fallback, matching the existing
 *   [com.charles.pocketassistant.util.ReminderScheduler] behaviour.
 * - A snoozed task's alarm uses `max(dueAtLocal, snoozedUntilMillis)`.
 * - After a recurring alarm fires, the next occurrence is computed from the
 *   unchanged `recurrenceAnchor` via
 *   [com.charles.pocketassistant.data.recurrence.RecurrenceEngine] and a new
 *   alarm is scheduled — the task row is never mutated by the alarm path.
 * - `dueAtLocal` advances only on completion (existing repository behaviour).
 */
object AlarmScheduler {

    const val TAG = "AlarmScheduler"

    /**
     * PendingIntent request code for a task's alarm. Stable across reschedules.
     * Task ids are String UUIDs, so the code is derived from the id's hashCode
     * (same convention as [com.charles.pocketassistant.util.ReminderScheduler]).
     */
    private fun alarmRequestCode(taskId: String): Int = taskId.hashCode()

    private fun alarmPendingIntent(context: Context, task: TaskEntity): PendingIntent {
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            putExtra(AlarmReceiver.EXTRA_TASK_ID, task.id)
            putExtra(AlarmReceiver.EXTRA_TITLE, task.title)
        }
        return PendingIntent.getBroadcast(
            context,
            alarmRequestCode(task.id),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /**
     * Effective fire time for a task: the later of its due time and any
     * snooze marker. Snooze only delays; it never changes the due date.
     *
     * Uses [TaskEntity.dueAt] (epoch millis) — the same clock the alarm fires
     * on — so the snooze comparison is millis-vs-millis.
     */
    fun effectiveFireTime(task: TaskEntity): Long {
        val due = task.dueAt
        val snoozed = task.snoozedUntilMillis
        if (due == null) return snoozed ?: 0L
        return if (snoozed != null && snoozed > due) snoozed else due
    }

    /**
     * Schedules (or replaces) the alarm for one task. No-op when:
     * - the task is done,
     * - it has no due time,
     * - alarms are disabled in settings, or
     * - its effective fire time (due vs snooze marker) is in the past — a
     *   missed alarm is not re-fired; the task still shows in Upcoming/Today.
     */
    suspend fun schedule(context: Context, task: TaskEntity, settings: SettingsStore? = null) {
        val s = settings ?: SettingsStore(context)
        if (!s.alarmsEnabled()) {
            Log.d(TAG, "Alarms disabled in settings; not scheduling task ${task.id}")
            return
        }
        if (task.isDone) {
            Log.d(TAG, "Task ${task.id} is done; no alarm")
            return
        }
        if (task.dueAt == null) {
            Log.d(TAG, "Task ${task.id} has no due time; no alarm")
            return
        }

        val fireAt = effectiveFireTime(task)
        val now = System.currentTimeMillis()
        if (fireAt <= now) {
            Log.d(TAG, "Task ${task.id} fire time $fireAt is in the past; no alarm")
            return
        }

        setAlarm(context, task, fireAt)
    }

    /** Schedules the snooze re-alarm for a task at [snoozedUntil]. */
    suspend fun scheduleSnooze(context: Context, task: TaskEntity, snoozedUntil: Long) {
        val s = SettingsStore(context)
        if (!s.alarmsEnabled()) return
        setAlarm(context, task, snoozedUntil)
    }

    private fun setAlarm(context: Context, task: TaskEntity, fireAt: Long) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pendingIntent = alarmPendingIntent(context, task)
        val exact = canScheduleExact(context)

        try {
            if (exact) {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP, fireAt, pendingIntent
                )
            } else {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP, fireAt, pendingIntent
                )
            }
            Log.i(TAG, "Scheduled ${if (exact) "exact" else "inexact"} alarm for task ${task.id} at $fireAt")
        } catch (e: SecurityException) {
            // Lost the permission between check and set — fall back to inexact.
            Log.w(TAG, "Exact alarm denied for task ${task.id}; using inexact", e)
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fireAt, pendingIntent)
        }
    }

    /** Cancels a task's pending alarm (used when a task is deleted or done). */
    fun cancel(context: Context, taskId: String) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            putExtra(AlarmReceiver.EXTRA_TASK_ID, taskId)
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            alarmRequestCode(taskId),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        alarmManager.cancel(pendingIntent)
        Log.i(TAG, "Cancelled alarm for task $taskId")
    }

    /**
     * Reschedules alarms for every open task with a due time. Called from the
     * boot/timezone/time-changed receivers.
     *
     * Past-due open tasks are not silently dropped: for a recurring task the
     * next occurrence is computed from the unchanged anchor
     * ([com.charles.pocketassistant.data.recurrence.RecurrenceEngine]) and
     * scheduled without mutating the task row; for a one-off task nothing is
     * scheduled (its alarm already passed — the task stays visible in lists).
     */
    fun rescheduleAll(context: Context) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            val s = SettingsStore(context)
            if (!s.alarmsEnabled()) {
                Log.i(TAG, "Alarms disabled; rescheduleAll is a no-op")
                return@launch
            }
            val db = AppModule.instance(context)
            val tasks = db.taskDao().getAllOpenWithDue()
            val now = System.currentTimeMillis()
            var scheduled = 0
            for (task in tasks) {
                val fireAt = effectiveFireTime(task)
                if (fireAt > now) {
                    setAlarm(context, task, fireAt)
                    scheduled++
                } else {
                    // Missed occurrence: recurring tasks roll forward from the
                    // anchor (read-only — the task row is never mutated here).
                    val next = nextOccurrenceFromAnchor(task, afterMillis = now)
                    if (next != null) {
                        setAlarm(context, task.copy(dueAt = next), next)
                        scheduled++
                        Log.i(TAG, "Task ${task.id} missed its occurrence; scheduled next at $next")
                    }
                }
            }
            Log.i(TAG, "rescheduleAll: $scheduled alarm(s) set from ${tasks.size} open task(s)")
        }
    }

    /**
     * Next occurrence strictly after [afterMillis] for a recurring task,
     * computed from its immutable [TaskEntity.recurrenceAnchor] (falling back
     * to [TaskEntity.dueAtLocal] for legacy rows). Null for one-off tasks or
     * unparseable anchors. Never mutates anything.
     */
    fun nextOccurrenceFromAnchor(task: TaskEntity, afterMillis: Long): Long? {
        val recurrence = com.charles.pocketassistant.data.recurrence.Recurrence.fromName(task.recurrence)
        if (recurrence == com.charles.pocketassistant.data.recurrence.Recurrence.NONE) return null
        val anchor = task.recurrenceAnchor ?: task.dueAtLocal ?: return null
        return com.charles.pocketassistant.data.recurrence.RecurrenceEngine.nextOccurrence(
            recurrence = recurrence,
            dueAtLocal = anchor,
            timeZone = task.timeZone,
            afterMillis = afterMillis,
            feb29Policy = com.charles.pocketassistant.data.recurrence.Feb29Policy.fromName(task.feb29Policy)
        )
    }

    /** Mirrors ReminderScheduler's exact-alarm capability check. */
    fun canScheduleExact(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            alarmManager.canScheduleExactAlarms()
        } else {
            true
        }
    }
}