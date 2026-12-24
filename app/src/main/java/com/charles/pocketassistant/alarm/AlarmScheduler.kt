package com.charles.pocketassistant.alarm

import android.app.ActivityOptions
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import com.charles.pocketassistant.data.datastore.SettingsStore
import com.charles.pocketassistant.data.db.PocketAssistantDatabase
import com.charles.pocketassistant.di.AppModule
import com.charles.pocketassistant.data.db.entity.TaskEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.charles.pocketassistant.util.ReminderScheduler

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
     * PendingIntent identity for a task's alarm: a data URI unique per task
     * (round-3b defect 6) plus the full 32-bit hash of the task id as request
     * code. Extras are NOT part of PendingIntent identity, so without a unique
     * URI two tasks with colliding hashCodes would share one PendingIntent and
     * the later schedule() would silently overwrite the earlier alarm.
     */
    fun alarmRequestCode(taskId: String): Int = taskId.hashCode()

    fun alarmUri(taskId: String): Uri =
        Uri.parse("pocketassistant://alarm/${Uri.encode(taskId)}")

    /**
     * Round 12: distinct PendingIntent identity for the AlarmManager
     * **activity** alarm (the notification-disabled presentation path).
     *
     * Identity = request code + data URI + action + component, so this must
     * never collide with:
     * - broadcast alarm: [alarmRequestCode] + [alarmUri]
     * - snooze/dismiss actions: `taskId.hashCode() xor 0x515A0000 / 0x333C0000`
     *   + `pocketassistant://alarm/<action>/<id>`
     * - ring content intent: `2000 + taskId.hashCode()` + `pocketalarm://task/<id>`
     * - full-screen-intent activity: `taskId.hashCode() xor 0x7A110000`
     *   + `pocketalarm://alarm/<id>` (same component as this one, so the
     *   request code and URI must differ — they do: 0x411A0000 xor and
     *   `pocketalarm://activity/` vs `pocketalarm://alarm/`).
     *
     * The distinct URI scheme (`pocketalarm://activity/`) also keeps the
     * data-URI component unique even if the request-code derivation ever
     * changed.
     */
    private const val ACTIVITY_ALARM_REQUEST_CODE_XOR = 0x411A0000

    fun activityAlarmRequestCode(taskId: String): Int =
        taskId.hashCode() xor ACTIVITY_ALARM_REQUEST_CODE_XOR

    fun activityAlarmUri(taskId: String): Uri =
        Uri.parse("pocketalarm://activity/${Uri.encode(taskId)}")

    /**
     * Round 13: Creates the ActivityOptions bundle for BAL (background activity launch) opt-in.
     * Since Android 14 (API 34), PendingIntents must explicitly opt in to background activity launch
     * or AlarmManager cannot present activities. Returns null below API 34 (not needed on older Android).
     */
    internal fun activityAlarmOptions(): Bundle? {
        return if (Build.VERSION.SDK_INT >= 34) {
            ActivityOptions.makeBasic()
                .setPendingIntentCreatorBackgroundActivityStartMode(
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                )
                .toBundle()
        } else {
            null
        }
    }

    /**
     * Builds the activity PendingIntent delivered by AlarmManager when the
     * presentation must bypass notifications (round 12). Same intent shape
     * as the full-screen-intent PendingIntent and the round-11 direct
     * launch: data + EXTRA_TASK_ID + EXTRA_TITLE + NEW_TASK, targeting
     * [AlarmActivity]. FLAG_UPDATE_CURRENT + FLAG_IMMUTABLE so repeated
     * schedules replace the slot instead of stacking.
     * 
     * Round 13: Includes BAL opt-in options bundle on API 34+ so AlarmManager
     * can present the activity without background-launch restrictions.
     */
    private fun activityAlarmPendingIntent(context: Context, task: TaskEntity): PendingIntent {
        val intent = Intent(context, AlarmActivity::class.java).apply {
            data = activityAlarmUri(task.id)
            putExtra(AlarmReceiver.EXTRA_TASK_ID, task.id)
            putExtra(AlarmReceiver.EXTRA_TITLE, task.title)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (Build.VERSION.SDK_INT >= 34) {
            val options = activityAlarmOptions()
            PendingIntent.getActivity(
                context,
                activityAlarmRequestCode(task.id),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                options
            )
        } else {
            PendingIntent.getActivity(
                context,
                activityAlarmRequestCode(task.id),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }

    private fun alarmPendingIntent(context: Context, task: TaskEntity): PendingIntent {
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            data = alarmUri(task.id)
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
     * Round-3b defect 3: the single pure decision for "when (if ever) should
     * this task alarm next?", used by [schedule], [rescheduleAll] and the
     * import path so they can never disagree.
     *
     * Precedence:
     * 1. A FUTURE snooze marker wins (the user explicitly delayed the alarm).
     * 2. Otherwise a FUTURE due time wins.
     * 3. Otherwise, for a recurring task, the next occurrence strictly after
     *    [nowMillis] computed from the immutable anchor (row never mutated).
     * 4. Otherwise null — a past one-off whose alarm already passed is not
     *    re-fired; the task stays visible in Upcoming/Today.
     *
     * Pure: no Android, no Room, no clock reads beyond the argument.
     */
    fun nextAlarmTime(task: TaskEntity, nowMillis: Long): Long? {
        if (task.isDone) return null
        val snoozed = task.snoozedUntilMillis
        if (snoozed != null && snoozed > nowMillis) return snoozed
        val due = task.dueAt
        if (due != null && due > nowMillis) return due
        return nextOccurrenceFromAnchor(task, afterMillis = nowMillis)
    }

    /**
     * Schedules (or replaces) the alarm for one task using
     * [nextAlarmTime]. No-op when the task is done, alarms are disabled in
     * settings, or [nextAlarmTime] is null (no due time, or a past one-off
     * whose alarm already passed — the task still shows in Upcoming/Today).
     *
     * A past-due RECURRING task is not dropped: [nextAlarmTime] rolls it
     * forward from the anchor (round-3b defect 3), so schedule() arms the
     * next occurrence without mutating the row.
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
        val fireAt = nextAlarmTime(task, System.currentTimeMillis())
        if (fireAt == null || fireAt <= System.currentTimeMillis()) {
            // No future occurrence: cancel any stale alarm instead of leaving it pending.
            Log.d(TAG, "Task ${task.id} has no future alarm time (no due or past one-off); cancelling stale alarm")
            cancel(context, task.id)
            return
        }
        setAlarm(context, task, fireAt)
    }

    /**
     * Round-3b defect 1: re-read the task from Room and sync its alarm to the
     * FRESH row. Use after any mutation that can change the task (complete,
     * reopen, edit due date) — never pass a stale snapshot:
     * - done or missing row -> cancel any pending alarm
     * - open row -> schedule from [nextAlarmTime] (a completed recurring task
     *   stays OPEN with an advanced dueAt, so it gets the new occurrence)
     */
    suspend fun sync(context: Context, taskId: String) {
        val db = AppModule.instance(context)
        val fresh = db.taskDao().getById(taskId)
        if (fresh == null || fresh.isDone) {
            cancel(context, taskId)
            return
        }
        schedule(context, fresh)
    }

    /**
     * Schedules the snooze re-alarm for a task at [snoozedUntil].
     *
     * Round-3b defect 2: this replaces the single fired slot — the receiver
     * already armed the next recurrence when the alarm fired, and arming the
     * snooze uses the same PendingIntent identity, so the snooze REPLACES the
     * occurrence slot (no double ring). When the snoozed alarm fires,
     * [AlarmReceiver] arms the following occurrence again.
     */
    suspend fun scheduleSnooze(context: Context, task: TaskEntity, snoozedUntil: Long) {
        val s = SettingsStore(context)
        if (!s.alarmsEnabled()) return
        setAlarm(context, task, snoozedUntil)
    }

    /**
     * Arms a specific occurrence instant for a task (round-3b defect 2). Used
     * by [AlarmReceiver] after a recurring alarm fires: the next occurrence is
     * computed read-only from the anchor and scheduled without mutating the
     * row. The task copy only overrides `dueAt` for logging/identity; nothing
     * is written to the database.
     */
    suspend fun scheduleOccurrence(context: Context, task: TaskEntity, fireAt: Long) {
        val s = SettingsStore(context)
        if (!s.alarmsEnabled()) return
        setAlarm(context, task, fireAt)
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

        // Round 12: when notifications are disabled (or the alarm channel is
        // muted), no notification UI can present the alarm — the round-11
        // direct launch is blocked by Android's background-activity-launch
        // restriction. Register a SECOND alarm whose PendingIntent targets
        // AlarmActivity itself: AlarmManager delivers activity PendingIntents
        // with the background-launch privilege, so the screen appears at the
        // fire instant. Same instant, same exact/inexact policy as the
        // broadcast alarm above.
        if (presentationRequiresActivityAlarm(context)) {
            val activityIntent = activityAlarmPendingIntent(context, task)
            try {
                if (exact) {
                    alarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP, fireAt, activityIntent
                    )
                } else {
                    alarmManager.setAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP, fireAt, activityIntent
                    )
                }
                Log.i(TAG, "Scheduled activity alarm for task ${task.id} at $fireAt (notifications disabled)")
            } catch (e: SecurityException) {
                Log.w(TAG, "Exact activity alarm denied for task ${task.id}; using inexact", e)
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fireAt, activityIntent)
            }
        }
    }

    /**
     * Round 12: whether the app can post notifications at all right now.
     * Mirrors [AlarmRingService]'s check (app-level notifications enabled +
     * the alarm channel's importance) and feeds
     * [AlarmPresentation.requiresActivityAlarm].
     */
    private fun presentationRequiresActivityAlarm(context: Context): Boolean {
        val notificationsEnabled =
            androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()
        val channelImportance = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            context.getSystemService(android.app.NotificationManager::class.java)
                ?.getNotificationChannel(AlarmRingService.CHANNEL_ID)?.importance
                ?: android.app.NotificationManager.IMPORTANCE_HIGH
        } else {
            android.app.NotificationManager.IMPORTANCE_HIGH
        }
        return AlarmPresentation.requiresActivityAlarm(notificationsEnabled, channelImportance)
    }

    /** Cancels a task's pending alarm (used when a task is deleted or done). */
    fun cancel(context: Context, taskId: String) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            data = alarmUri(taskId)
            putExtra(AlarmReceiver.EXTRA_TASK_ID, taskId)
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            alarmRequestCode(taskId),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        alarmManager.cancel(pendingIntent)

        // Round 12: cancel the activity alarm too (same identity as the one
        // registered in setAlarm), so no orphan activity alarm survives a
        // delete/complete/dismiss/snooze/alarms-off/reschedule.
        val activityIntent = Intent(context, AlarmActivity::class.java).apply {
            data = activityAlarmUri(taskId)
            putExtra(AlarmReceiver.EXTRA_TASK_ID, taskId)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val activityPendingIntent = PendingIntent.getActivity(
            context,
            activityAlarmRequestCode(taskId),
            activityIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        alarmManager.cancel(activityPendingIntent)
        Log.i(TAG, "Cancelled alarm for task $taskId (broadcast + activity)")
    }

    /**
     * Reschedules alarms for every open task with a due time. Called from the
     * boot/timezone/time-changed receivers and when alarms are re-enabled
     * (round-3b defect 7).
     *
     * Every task goes through [nextAlarmTime]: future snooze or future due
     * arms directly; a past-due recurring task rolls forward from its unchanged
     * anchor ([com.charles.pocketassistant.data.recurrence.RecurrenceEngine],
     * row never mutated); a past one-off gets nothing (its alarm already
     * passed — the task stays visible in lists).
     */
    fun rescheduleAll(context: Context) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            val s = SettingsStore(context)
            if (!s.alarmsEnabled()) {
                Log.i(TAG, "Alarms disabled; rescheduleAll is a no-op")
                // Round-3c defect B: cancel legacy ReminderReceiver alarms too,
                // so existing installs get cleaned up when alarms are turned off.
                val db = AppModule.instance(context)
                val tasks = db.taskDao().getAllOpenWithDue()
                val reminderScheduler = ReminderScheduler(context)
                for (task in tasks) {
                    // Round-3c defect B: importedReminderId is in ViewModels.kt; inline the same logic here.
                    val reminderId = java.util.UUID.nameUUIDFromBytes(
                        ("import:${task.id}:default").toByteArray()
                    ).toString()
                    reminderScheduler.cancel(reminderId)
                }
                return@launch
            }
            val db = AppModule.instance(context)
            val tasks = db.taskDao().getAllOpenWithDue()
            val now = System.currentTimeMillis()
            var scheduled = 0
            var cancelled = 0
            for (task in tasks) {
                val fireAt = nextAlarmTime(task, now)
                if (fireAt != null && fireAt > now) {
                    setAlarm(context, task, fireAt)
                    scheduled++
                    if (task.dueAt != null && fireAt != task.dueAt) {
                        Log.i(TAG, "Task ${task.id} rolled forward; scheduled next at $fireAt")
                    }
                } else {
                    // No future occurrence: cancel stale alarm.
                    cancel(context, task.id)
                    cancelled++
                }
            }
            Log.i(TAG, "rescheduleAll: $scheduled alarm(s) set, $cancelled cancelled, from ${tasks.size} open task(s)")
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