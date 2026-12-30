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
     * @param timeZone the DEVICE/display zone: bounds the expansion window and
     *   is only a default. Occurrence calendar days and wall times are computed
     *   in each TASK'S OWN timezone (round-21 DEFECT 1); occurrences near a day
     *   boundary still land on days inside the visible month thanks to the
     *   [monthRange] buffer.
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
                // Round-21 DEFECT 1: the calendar day is the occurrence's local
                // date IN THE TASK'S OWN TIMEZONE, not the device/display zone.
                // A Madrid midnight occurrence is the previous evening in New
                // York; bucketing it there moved it to the wrong day (the
                // round-20 device failure). Grid filtering still works because
                // the grid's displayed-month LocalDates come from the same
                // task-zone calendar days the occurrences are seeded from.
                val local = Instant.ofEpochMilli(millis).atZone(taskZone).toLocalDate()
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
        // Round-21 DEFECT 2: round-2 format design — a DATE-ONLY anchor
        // ("yyyy-MM-dd") carries the DATE; dueAtLocal carries the WALL TIME.
        // A bare date parsed by the engine means midnight, so the stored wall
        // time (17:29:29 etc.) was lost and occurrences rendered 00:00. Combine
        // the anchor date with dueAtLocal's time-of-day (in the task zone) here;
        // the engine's public contract and stored data are untouched.
        val seed = seedFor(task, anchor)
        val policy = Feb29Policy.fromName(task.feb29Policy)
        val anchorMillis = anchorMillisFor(task, seed)
        val expandFrom =
            if (recurrence != Recurrence.NONE && anchorMillis != null && anchorMillis < rangeStart) {
                anchorMillis
            } else {
                rangeStart
            }
        return if (recurrence == Recurrence.NONE) {
            // One-off: a single date. Use the seed (or dueAt millis) —
            // occurrencesInWindow with NONE returns it only when inside the window.
            if (!seed.isNullOrBlank()) {
                RecurrenceEngine.occurrencesInWindow(
                    recurrence = Recurrence.NONE,
                    dueAtLocal = seed,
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
                dueAtLocal = seed,
                timeZone = task.timeZone,
                startMillis = expandFrom,
                endMillis = maxOf(rangeEnd, expandFrom + 1),
                feb29Policy = policy
            ).filter { it in rangeStart until rangeEnd }
        }
    }

    /**
     * Round-21 DEFECT 2: the engine seed for one task. When [anchor] is a full
     * datetime (length > 10, i.e. not yyyy-MM-dd) it is returned unchanged —
     * existing behavior and tests stay green. When it is date-only, the anchor
     * DATE is combined with the WALL TIME of [TaskEntity.dueAtLocal] (same task
     * zone); if dueAtLocal has no time-of-day, midnight is kept (old behavior).
     */
    private fun seedFor(task: TaskEntity, anchor: String?): String? {
        if (anchor.isNullOrBlank()) return anchor
        if (anchor.trim().length > 10) return anchor
        val due = task.dueAtLocal?.trim()
        if (due == null || due.length <= 10) return anchor
        return runCatching {
            val anchorDate = java.time.LocalDate.parse(anchor.take(10))
            val time = java.time.LocalTime.parse(due.substring(11, minOf(due.length, 19)))
            "${anchorDate}T${time}"
        }.getOrDefault(anchor)
    }

    /**
     * Epoch millis of the anchor string (task's own timezone), null when absent.
     * Used only for the pre-window compensation above.
     */
    private fun anchorMillisFor(task: TaskEntity, seed: String?): Long? {
        if (seed.isNullOrBlank()) return null
        return try {
            val zone = resolveZone(task.timeZone)
            val parsed = java.time.LocalDateTime.parse(seed.take(19))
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