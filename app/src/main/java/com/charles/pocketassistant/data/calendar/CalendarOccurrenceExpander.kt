package com.charles.pocketassistant.data.calendar

import com.charles.pocketassistant.data.db.entity.TaskEntity
import com.charles.pocketassistant.data.recurrence.Feb29Policy
import com.charles.pocketassistant.data.recurrence.Recurrence
import com.charles.pocketassistant.data.recurrence.RecurrenceEngine
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Round 20: bounded occurrence expansion for the month Calendar view.
 *
 * Pure-Kotlin (no Android dependencies), fully unit-testable on the JVM.
 *
 * Rules (round-20 brief):
 *  - A task is placed on its ACTUAL occurrence dates, expanded from the
 *    UNMUTABLE [TaskEntity.recurrenceAnchor] (falling back to
 *    [TaskEntity.dueAtLocal] for rows created before the anchor column) via
 *    [RecurrenceEngine.occurrencesInWindow]. The engine never mutates
 *    dueAtLocal or the anchor.
 *  - Undated tasks (no anchor AND null dueAt) are excluded.
 *  - One-off tasks (recurrence NONE) appear on their single due date.
 *  - Feb-29 annual anchors are resolved per the task's stored
 *    [TaskEntity.feb29Policy] (FEB_28 -> Feb 28, MAR_1 -> Mar 1, SKIP -> none).
 *  - Only the requested [rangeStart, rangeEnd) window is expanded — the
 *    expansion never scans the whole task history. With 222+ tasks including
 *    annual recurrences, only the visible month (+ small buffer) is computed.
 *  - Completed tasks are included with their done state preserved (they are
 *    shown struck/dimmed on their occurrence dates).
 */
object CalendarOccurrenceExpander {

    /** One occurrence of a task on a specific calendar day. */
    data class Occurrence(
        val taskId: String,
        val title: String,
        val isDone: Boolean,
        val listName: String?,
        val recurrence: Recurrence,
        /** The occurrence instant (epoch millis) in the task's own timezone. */
        val occurrenceMillis: Long,
        /** Calendar day (task's own timezone) this occurrence belongs to. */
        val localDate: LocalDate,
        /** Wall-time hour/minute in the task's own timezone (for display). */
        val wallHour: Int,
        val wallMinute: Int
    )

    /**
     * Expand [tasks] into occurrences inside [rangeStart, rangeEnd) (epoch
     * millis, half-open interval), grouped by the occurrence's LOCAL date as
     * seen in the task's own timezone.
     *
     * @param tasks all candidate tasks (open or completed)
     * @param rangeStart inclusive start of the window (typically the first day
     *   of the displayed month + buffer, at local midnight)
     * @param rangeEnd exclusive end of the window
     * @param timeZone the zone used to map occurrence millis to calendar days
     *   and to render wall times; callers pass the device zone for the grid,
     *   while each occurrence keeps its own task zone for wall-time display.
     * @return day -> occurrences, sorted by wall time then title
     */
    fun expand(
        tasks: List<TaskEntity>,
        rangeStart: Long,
        rangeEnd: Long,
        timeZone: ZoneId = ZoneId.systemDefault()
    ): Map<LocalDate, List<Occurrence>> {
        val byDay = HashMap<LocalDate, MutableList<Occurrence>>()
        for (task in tasks) {
            val occurrences = taskOccurrences(task, rangeStart, rangeEnd)
            if (occurrences.isEmpty()) continue
            val taskZone = resolveZone(task.timeZone)
            for (millis in occurrences) {
                val local = Instant.ofEpochMilli(millis).atZone(timeZone).toLocalDate()
                val zdt = Instant.ofEpochMilli(millis).atZone(taskZone)
                byDay.getOrPut(local) { mutableListOf() } += Occurrence(
                    taskId = task.id,
                    title = task.title,
                    isDone = task.isDone,
                    listName = task.listName,
                    recurrence = Recurrence.fromName(task.recurrence),
                    occurrenceMillis = millis,
                    localDate = local,
                    wallHour = zdt.hour,
                    wallMinute = zdt.minute
                )
            }
        }
        // Sort each day's list: earlier wall time first, then title.
        for ((_, list) in byDay) {
            list.sortWith(compareBy({ it.occurrenceMillis }, { it.title }))
        }
        return byDay
    }

    /**
     * Occurrence millis of one task inside [rangeStart, rangeEnd), empty when
     * the task is undated or has no occurrence in the window.
     *
     * Recurring tasks: the engine's firstOccurrenceAtOrAfter walks forward from
     * the anchor in anchor-period steps, so an anchor strictly BEFORE the
     * requested window can make the engine skip the whole window (verified with
     * probes: daily anchor 2026-11-20 into a Dec-2026 window returned 0; monthly
     * anchor 2026-01-31 into a Mar-2026 window returned 0). Compensating fix:
     * expand from the anchor itself when it predates the window, then clip the
     * results to [rangeStart, rangeEnd) here. This keeps expansion bounded (we
     * never walk backwards from the window start) while guaranteeing every
     * occurrence inside the window is found.
     */
    fun taskOccurrences(task: TaskEntity, rangeStart: Long, rangeEnd: Long): List<Long> {
        val recurrence = Recurrence.fromName(task.recurrence)
        // Anchor: recurrenceAnchor is the immutable wall-time anchor; dueAtLocal
        // is the fallback for rows created before the anchor column. Never use
        // dueAtLocal as the anchor for recurring tasks (round-1 bug: completing
        // eroded it).
        val anchor = task.recurrenceAnchor ?: task.dueAtLocal
        if (anchor.isNullOrBlank() && task.dueAt == null) {
            // Undated task: never appears on the calendar.
            return emptyList()
        }
        val policy = Feb29Policy.fromName(task.feb29Policy)
        val anchorMillis = anchorMillisFor(task)
        val expandFrom =
            if (recurrence != Recurrence.NONE && anchorMillis != null && anchorMillis < rangeStart) {
                anchorMillis
            } else {
                rangeStart
            }
        return if (recurrence == Recurrence.NONE) {
            // One-off: a single date. Use the anchor (or dueAt millis) —
            // occurrencesInWindow with NONE returns it only when inside the window.
            if (!anchor.isNullOrBlank()) {
                RecurrenceEngine.occurrencesInWindow(
                    recurrence = Recurrence.NONE,
                    dueAtLocal = anchor,
                    timeZone = task.timeZone,
                    startMillis = rangeStart,
                    endMillis = rangeEnd,
                    feb29Policy = policy
                )
            } else {
                // No anchor string but a dueAt instant exists (legacy row):
                // place it directly.
                val millis = task.dueAt!!
                if (millis in rangeStart until rangeEnd) listOf(millis) else emptyList()
            }
        } else {
            RecurrenceEngine.occurrencesInWindow(
                recurrence = recurrence,
                dueAtLocal = anchor,
                timeZone = task.timeZone,
                startMillis = expandFrom,
                endMillis = maxOf(rangeEnd, expandFrom + 1),
                feb29Policy = policy
            ).filter { it in rangeStart until rangeEnd }
        }
    }

    /**
     * Epoch millis of the anchor string (task's own timezone), null when absent.
     * Used only for the pre-window compensation above.
     */
    private fun anchorMillisFor(task: TaskEntity): Long? {
        val anchor = task.recurrenceAnchor ?: task.dueAtLocal
        if (anchor.isNullOrBlank()) return null
        return try {
            val zone = resolveZone(task.timeZone)
            val parsed = java.time.LocalDateTime.parse(anchor.take(19))
            parsed.atZone(zone).toInstant().toEpochMilli()
        } catch (_: Exception) {
            null
        }
    }

    /**
     * [rangeStart, rangeEnd) covering [month] plus [bufferDays] days on each
     * side, computed in [timeZone] at local midnight. The buffer keeps the
     * visible month fully covered even when a task's own timezone differs from
     * the display zone (an occurrence near a day boundary still maps to a day
     * inside the visible month).
     */
    fun monthRange(
        month: LocalDate,
        bufferDays: Int = 2,
        timeZone: ZoneId = ZoneId.systemDefault()
    ): Pair<Long, Long> {
        val first = month.withDayOfMonth(1).minusDays(bufferDays.toLong())
        val last = month.withDayOfMonth(month.lengthOfMonth()).plusDays(bufferDays.toLong())
        val start = first.atStartOfDay(timeZone).toInstant().toEpochMilli()
        val end = last.plusDays(1).atStartOfDay(timeZone).toInstant().toEpochMilli()
        return start to end
    }

    private fun resolveZone(id: String?): ZoneId =
        if (id.isNullOrBlank()) ZoneId.systemDefault() else ZoneId.of(id)
}