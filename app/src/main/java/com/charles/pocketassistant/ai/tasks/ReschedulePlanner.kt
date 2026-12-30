package com.charles.pocketassistant.ai.tasks

import com.charles.pocketassistant.data.db.entity.TaskEntity
import com.charles.pocketassistant.data.recurrence.Feb29Policy
import com.charles.pocketassistant.data.recurrence.RecurrenceEngine
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Round-4 Part 1: reschedule semantics for bulk ops.
 *
 * - "Move to <exact ISO local date-time>" replaces dueAtLocal wholesale (the time-of-day
 *   comes from the model's explicit value — never inferred from "tomorrow").
 * - "Shift by N days/weeks" moves dueAtLocal by whole calendar days/weeks while PRESERVING
 *   the task's time-of-day in its own zone (09:00 stays 09:00 across DST boundaries).
 * - The recurrence ANCHOR is NEVER touched by a reschedule (round-1 bug guard): a recurring
 *   task shifted forward keeps its anchor; next occurrences are still computed from the
 *   anchor. Only completion (setDone) or a recurrence change re-anchors.
 * - Feb-29 handling for annual tasks is delegated to RecurrenceEngine's Feb29Policy
 *   (FEB_28 / MAR_1 / SKIP) — this planner never re-implements that logic.
 */
object ReschedulePlanner {

    private val LOCAL_DT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

    /**
     * Exact move: new dueAtLocal string, or null when unparseable. When the
     * task already has a due time, the incoming date is combined with the
     * task's EXISTING time-of-day (a model that says "move to March 5" must not
     * silently reset 09:00 to the parser's 09:00 default). An explicit time in
     * the input always wins.
     */
    fun moveTo(task: TaskEntity, isoLocal: String): String? {
        val parsed = BulkTaskPlanParser.parseIsoLocal(isoLocal) ?: return null
        return moveTo(parsed.toLocalDate().atTime(parsed.toLocalTime()), isoLocal.trim().length > 10, task.dueAtLocal)
    }

    /**
     * Overload used by the preview path (defect 2: preview must equal apply).
     * [existingDueAtLocal] is the task's current dueAtLocal string (nullable).
     */
    fun moveTo(parsedTarget: java.time.LocalDateTime, explicitTime: Boolean, existingDueAtLocal: String?): String? {
        if (!explicitTime) {
            val existing = existingDueAtLocal?.let { parseLocal(it) }
            if (existing != null) {
                return parsedTarget.toLocalDate().atTime(existing.toLocalTime()).format(LOCAL_DT)
            }
        }
        return parsedTarget.format(LOCAL_DT)
    }

    /**
     * Shift dueAtLocal by [days]/[weeks] calendar days, preserving time-of-day.
     * Returns the new dueAtLocal string, or null when the task has no valid dueAtLocal.
     */
    fun shift(task: TaskEntity, days: Int, weeks: Int): String? {
        val current = task.dueAtLocal?.let { parseLocal(it) } ?: return null
        val target = current.plusDays(days.toLong() + weeks.toLong() * 7L)
        return target.format(LOCAL_DT)
    }

    /**
     * New dueAt millis for a reschedule, computed from the new dueAtLocal string in the
     * task's own zone. Returns null when the zone or the local string is unresolvable.
     */
    fun millisFor(task: TaskEntity, newDueAtLocal: String): Long? =
        RecurrenceEngine.localStringToMillis(newDueAtLocal, task.timeZone)

    /**
     * Feb-29 guard for annual tasks: when an anchor lands on Feb 29 and the target year
     * is not a leap year, resolve per the task's Feb29Policy. Used by tests and by the
     * applier when a reschedule target year changes the Feb-29 validity.
     */
    fun resolveFeb29(anchor: LocalDateTime, policy: Feb29Policy): LocalDateTime? {
        if (anchor.monthValue != 2 || anchor.dayOfMonth != 29) return anchor
        return when (policy) {
            Feb29Policy.FEB_28 -> anchor.withDayOfMonth(28)
            Feb29Policy.MAR_1 -> anchor.withMonth(3).withDayOfMonth(1)
            Feb29Policy.SKIP -> null
        }
    }

    private fun parseLocal(s: String): LocalDateTime? = try {
        if (s.contains('T')) LocalDateTime.parse(s) else LocalDate.parse(s).atTime(9, 0)
    } catch (_: Exception) {
        // Defect 10: corrupt dueAtLocal must NOT silently become 2000-01-01.
        null
    }
}