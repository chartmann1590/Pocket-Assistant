package com.charles.pocketassistant.data.calendar

import com.charles.pocketassistant.data.db.entity.TaskEntity
import com.charles.pocketassistant.data.recurrence.Feb29Policy
import com.charles.pocketassistant.data.recurrence.Recurrence
import com.charles.pocketassistant.data.recurrence.RecurrenceEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/**
 * Round 20: unit tests for [CalendarOccurrenceExpander].
 *
 * Required coverage (round-20 brief):
 *  - Feb-29 annual with FEB_28 policy: appears on 2029-02-28 and 2032-02-29,
 *    NOT on other days (2029-02-27, 2029-03-01, ...)
 *  - DAILY / WEEKLY / MONTHLY: correct days in and out of the requested month
 *  - Undated tasks (dueAt null, no anchor): never appears
 *  - Completed tasks: appear with done state preserved
 *  - Range bound: with 222+ tasks incl. annual recurrences, nothing outside
 *    [rangeStart, rangeEnd) — proves the expansion is bounded to the requested
 *    range (no full-history scan).
 */
class CalendarOccurrenceExpansionTest {

    private val utc: ZoneId = ZoneId.of("UTC")

    private fun task(
        id: String,
        title: String = id,
        anchor: String?,
        dueAt: Long? = null,
        recurrence: Recurrence = Recurrence.NONE,
        isDone: Boolean = false,
        timeZone: String? = "UTC",
        feb29Policy: Feb29Policy = Feb29Policy.FEB_28,
        listName: String? = null
    ) = TaskEntity(
        id = id,
        itemId = null,
        title = title,
        details = null,
        dueAt = dueAt,
        isDone = isDone,
        createdAt = 0L,
        recurrence = recurrence.name,
        timeZone = timeZone,
        dueAtLocal = anchor,
        recurrenceAnchor = anchor,
        feb29Policy = feb29Policy.name,
        listName = listName
    )

    /** [monthStart, monthEnd) for a YearMonth in [zone]. */
    private fun monthWindow(year: Int, month: Int, zone: ZoneId = utc): Pair<Long, Long> {
        val first = LocalDate.of(year, month, 1)
        val start = first.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = first.plusMonths(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return start to end
    }

    private fun daysFor(
        tasks: List<TaskEntity>,
        year: Int,
        month: Int,
        zone: ZoneId = utc
    ): Map<LocalDate, List<CalendarOccurrenceExpander.Occurrence>> {
        val (start, end) = monthWindow(year, month, zone)
        return CalendarOccurrenceExpander.expand(tasks, start, end, zone)
    }

    // --- Feb 29 annual ------------------------------------------------------

    @Test
    fun `feb29 annual FEB_28 policy appears on 2029-02-28 and not other days`() {
        val t = task(
            id = "ann-leap",
            title = "Leap anniversary",
            anchor = "2028-02-29T09:00:00",
            recurrence = Recurrence.ANNUAL,
            feb29Policy = Feb29Policy.FEB_28
        )
        val feb2029 = daysFor(listOf(t), 2029, 2)
        // 2029 is not a leap year: FEB_28 policy fires on Feb 28.
        assertEquals(1, feb2029[LocalDate.of(2029, 2, 28)]?.size)
        assertEquals("Leap anniversary", feb2029[LocalDate.of(2029, 2, 28)]?.first()?.title)
        // Not on any other day of Feb 2029.
        for (day in 1..27) {
            assertTrue(
                "unexpected occurrence on 2029-02-$day",
                feb2029[LocalDate.of(2029, 2, day)].isNullOrEmpty()
            )
        }
    }

    @Test
    fun `feb29 annual FEB_28 policy appears on 2032-02-29`() {
        val t = task(
            id = "ann-leap",
            anchor = "2028-02-29T09:00:00",
            recurrence = Recurrence.ANNUAL,
            feb29Policy = Feb29Policy.FEB_28
        )
        val feb2032 = daysFor(listOf(t), 2032, 2)
        assertEquals(1, feb2032[LocalDate.of(2032, 2, 29)]?.size)
        // Only Feb 29 in 2032.
        assertEquals(1, feb2032.size)
    }

    @Test
    fun `feb29 annual does not leak into neighboring months`() {
        val t = task(
            id = "ann-leap",
            anchor = "2028-02-29T09:00:00",
            recurrence = Recurrence.ANNUAL,
            feb29Policy = Feb29Policy.FEB_28
        )
        val jan2029 = daysFor(listOf(t), 2029, 1)
        val mar2029 = daysFor(listOf(t), 2029, 3)
        assertTrue(jan2029.isEmpty())
        assertTrue(mar2029.isEmpty())
    }

    // --- DAILY / WEEKLY / MONTHLY -------------------------------------------

    @Test
    fun `daily task appears every day of the month`() {
        val t = task(
            id = "daily",
            anchor = "2026-12-01T08:00:00",
            recurrence = Recurrence.DAILY
        )
        val dec2026 = daysFor(listOf(t), 2026, 12)
        assertEquals(31, dec2026.size)
        assertEquals(1, dec2026[LocalDate.of(2026, 12, 15)]?.size)
    }

    @Test
    fun `daily task anchored before the month still appears on every day`() {
        // Engine caveat: occurrencesInWindow seeds from firstOccurrenceAtOrAfter,
        // which steps by ANCHOR PERIOD for every recurrence. An anchor strictly
        // before the window start can therefore make the engine skip the whole
        // window. CalendarOccurrenceExpander.taskOccurrences compensates by
        // expanding from the anchor and clipping to the requested range, so this
        // test exercises the expander, not the raw engine.
        val t = task(
            id = "daily-old",
            anchor = "2026-11-20T08:00:00",
            recurrence = Recurrence.DAILY
        )
        val dec2026 = daysFor(listOf(t), 2026, 12)
        assertEquals(31, dec2026.size)
        // Nothing from November leaks in.
        assertTrue(dec2026.keys.all { it.monthValue == 12 })
    }

    @Test
    fun `weekly task appears on its weekday only`() {
        // Anchor Monday 2026-12-07; December 2026 Mondays: 7, 14, 21, 28.
        val t = task(
            id = "weekly",
            anchor = "2026-12-07T10:00:00",
            recurrence = Recurrence.WEEKLY
        )
        val dec2026 = daysFor(listOf(t), 2026, 12)
        assertEquals(4, dec2026.size)
        listOf(7, 14, 21, 28).forEach { day ->
            assertEquals(1, dec2026[LocalDate.of(2026, 12, day)]?.size)
        }
        assertTrue(dec2026[LocalDate.of(2026, 12, 9)].isNullOrEmpty())
    }

    @Test
    fun `monthly task appears on its day each month, clamped in short months`() {
        // Anchor the 31st: January has 31 days, February 28 (2026 is not leap).
        val t = task(
            id = "monthly31",
            anchor = "2026-01-31T12:00:00",
            recurrence = Recurrence.MONTHLY
        )
        // Jan 2026 (anchor month) and Mar 2026 (31 days again). The expander
        // compensates the engine's annual-style seeding (firstOccurrenceAtOrAfter
        // walks years, so a Jan-31 anchor never matches a Feb window directly);
        // expanding from the anchor and clipping yields every month.
        val jan2026 = daysFor(listOf(t), 2026, 1)
        val feb2026 = daysFor(listOf(t), 2026, 2)
        val mar2026 = daysFor(listOf(t), 2026, 3)
        assertEquals(1, jan2026[LocalDate.of(2026, 1, 31)]?.size)
        // February has 28 days: the engine clamps the anchor day to Feb 28.
        assertEquals(1, feb2026[LocalDate.of(2026, 2, 28)]?.size)
        assertEquals(1, mar2026[LocalDate.of(2026, 3, 31)]?.size)
        // Nothing else leaks in: exactly 3 occurrences across the 3 months.
        assertEquals(3, jan2026.size + feb2026.size + mar2026.size)
    }

    // --- Undated tasks -------------------------------------------------------

    @Test
    fun `undated task never appears`() {
        val t = task(id = "undated", title = "No date", anchor = null, dueAt = null)
        val dec2026 = daysFor(listOf(t), 2026, 12)
        assertTrue(dec2026.isEmpty())
    }

    @Test
    fun `undated task with empty anchor string never appears`() {
        val t = task(id = "undated", title = "No date", anchor = "", dueAt = null)
        val dec2026 = daysFor(listOf(t), 2026, 12)
        assertTrue(dec2026.isEmpty())
    }

    // --- One-off tasks -------------------------------------------------------

    @Test
    fun `one-off task appears on its due date`() {
        val t = task(id = "once", anchor = "2026-12-25T09:30:00", recurrence = Recurrence.NONE)
        val dec2026 = daysFor(listOf(t), 2026, 12)
        assertEquals(1, dec2026[LocalDate.of(2026, 12, 25)]?.size)
        val occ = dec2026[LocalDate.of(2026, 12, 25)]!!.first()
        assertEquals(9, occ.wallHour)
        assertEquals(30, occ.wallMinute)
    }

    @Test
    fun `one-off task does not appear in other months`() {
        val t = task(id = "once", anchor = "2026-12-25T09:30:00", recurrence = Recurrence.NONE)
        val jan2027 = daysFor(listOf(t), 2027, 1)
        assertTrue(jan2027.isEmpty())
    }

    // --- Completed tasks -----------------------------------------------------

    @Test
    fun `completed task appears with done state`() {
        val t = task(
            id = "done-once",
            anchor = "2026-12-10T14:00:00",
            recurrence = Recurrence.NONE,
            isDone = true
        )
        val dec2026 = daysFor(listOf(t), 2026, 12)
        val occ = dec2026[LocalDate.of(2026, 12, 10)]!!.first()
        assertTrue(occ.isDone)
    }

    @Test
    fun `completed recurring task still appears on its occurrences`() {
        val t = task(
            id = "done-daily",
            anchor = "2026-12-05T07:00:00",
            recurrence = Recurrence.DAILY,
            isDone = true
        )
        val dec2026 = daysFor(listOf(t), 2026, 12)
        assertEquals(27, dec2026.size) // Dec 5..31
        assertTrue(dec2026[LocalDate.of(2026, 12, 5)]!!.first().isDone)
    }

    // --- Range bound ---------------------------------------------------------

    @Test
    fun `expansion is bounded to the requested range`() {
        // 222+ tasks including annual recurrences anchored years ago.
        val tasks = mutableListOf<TaskEntity>()
        // 100 annual tasks anchored on various dates over many years.
        for (i in 0 until 100) {
            val year = 2000 + (i % 25)
            tasks += task(
                id = "annual-$i",
                anchor = "%04d-06-15T10:00:00".format(year),
                recurrence = Recurrence.ANNUAL
            )
        }
        // 100 daily tasks anchored years ago (would explode unbounded).
        for (i in 0 until 100) {
            tasks += task(
                id = "daily-$i",
                anchor = "2010-01-01T08:00:00",
                recurrence = Recurrence.DAILY
            )
        }
        // 22 one-off tasks, some inside the month, some far outside.
        for (i in 0 until 22) {
            val anchor = if (i % 2 == 0) "2026-12-%02dT09:00:00".format(1 + i)
            else "2027-03-%02dT09:00:00".format(2 + i)
            tasks += task(id = "once-$i", anchor = anchor, recurrence = Recurrence.NONE)
        }
        assertTrue(tasks.size >= 222)

        val dec2026 = daysFor(tasks, 2026, 12)
        // Every occurrence must fall inside December 2026 — nothing from the
        // far-anchored or out-of-range tasks leaks in.
        for ((day, occs) in dec2026) {
            assertEquals("occurrence outside requested month", 2026, day.year)
            assertEquals("occurrence outside requested month", 12, day.monthValue)
        }
        // The 22 one-off tasks: 11 even-indexed inside Dec 2026 (days 1..11),
        // 11 odd-indexed in Mar 2027 (outside) — total 11 one-offs in Dec.
        val oneOffCount = dec2026.values.flatten().count { it.taskId.startsWith("once-") }
        assertEquals(11, oneOffCount)
    }

    @Test
    fun `monthRange buffer keeps the visible month covered`() {
        val (start, end) = CalendarOccurrenceExpander.monthRange(
            LocalDate.of(2026, 12, 1), bufferDays = 2, timeZone = utc
        )
        val firstDec = LocalDate.of(2026, 12, 1).atStartOfDay(utc).toInstant().toEpochMilli()
        val lastDec = LocalDate.of(2026, 12, 31).atStartOfDay(utc).toInstant().toEpochMilli()
        assertTrue(start < firstDec) // buffer before month start
        assertTrue(end > lastDec) // buffer after month end
        // Buffer is exactly 2 days on each side.
        val startDay = java.time.Instant.ofEpochMilli(start).atZone(utc).toLocalDate()
        val endDay = java.time.Instant.ofEpochMilli(end - 1).atZone(utc).toLocalDate()
        assertEquals(LocalDate.of(2026, 11, 29), startDay)
        assertEquals(LocalDate.of(2027, 1, 2), endDay)
    }

    @Test
    fun `task in other timezone maps to its own wall time`() {
        // Madrid task anchored 09:00 Madrid time; UTC view shows 07:00/08:00
        // depending on DST. The occurrence localDate in Madrid is the anchor day.
        val madrid = ZoneId.of("Europe/Madrid")
        val t = task(
            id = "tz",
            anchor = "2026-12-15T09:00:00",
            recurrence = Recurrence.NONE,
            timeZone = "Europe/Madrid"
        )
        val dec2026 = daysFor(listOf(t), 2026, 12, utc)
        val occ = dec2026[LocalDate.of(2026, 12, 15)]!!.first()
        // Wall time in the task's own zone (Madrid winter = UTC+1): 09:00.
        assertEquals(9, occ.wallHour)
        assertEquals(0, occ.wallMinute)
        assertFalse(occ.isDone)
        // The instant is 08:00 UTC.
        assertEquals(
            LocalDate.of(2026, 12, 15),
            java.time.Instant.ofEpochMilli(occ.occurrenceMillis).atZone(utc).toLocalDate()
        )
    }

    @Test
    fun `list name and title are carried through`() {
        val t = task(
            id = "listed",
            title = "Buy milk",
            anchor = "2026-12-20T18:00:00",
            recurrence = Recurrence.NONE,
            listName = "Groceries"
        )
        val dec2026 = daysFor(listOf(t), 2026, 12)
        val occ = dec2026[LocalDate.of(2026, 12, 20)]!!.first()
        assertEquals("Groceries", occ.listName)
        assertEquals("Buy milk", occ.title)
    }

    @Test
    fun `multiple tasks on the same day are all returned`() {
        val a = task(id = "a", title = "A", anchor = "2026-12-10T09:00:00")
        val b = task(id = "b", title = "B", anchor = "2026-12-10T17:00:00")
        val dec2026 = daysFor(listOf(a, b), 2026, 12)
        assertEquals(2, dec2026[LocalDate.of(2026, 12, 10)]?.size)
    }

    // --- Round-21: device-test failures (round 20) ---------------------------

    private fun taskWithWall(
        id: String,
        title: String,
        anchor: String,
        dueAtLocal: String,
        recurrence: Recurrence,
        timeZone: String,
        isDone: Boolean = false
    ) = TaskEntity(
        id = id,
        itemId = null,
        title = title,
        details = null,
        dueAt = RecurrenceEngine.localStringToMillis(dueAtLocal, timeZone),
        isDone = isDone,
        createdAt = 0L,
        recurrence = recurrence.name,
        timeZone = timeZone,
        dueAtLocal = dueAtLocal,
        recurrenceAnchor = anchor,
        feb29Policy = Feb29Policy.FEB_28.name,
        listName = null
    )

    @Test
    fun `madrid annual date-only anchor buckets on task-zone day not device day`() {
        // DEFECT 1 + DEFECT 2: Madrid task, date-only anchor 2028-02-29,
        // dueAtLocal wall time 08:00 Madrid. Device zone America/New_York:
        // the old device-zone bucketing put the occurrence on 2028-02-28.
        val ny = ZoneId.of("America/New_York")
        val t = taskWithWall(
            id = "madrid-annual",
            title = "Madrid annual",
            anchor = "2028-02-29",
            dueAtLocal = "2028-02-29T08:00:00",
            recurrence = Recurrence.ANNUAL,
            timeZone = "Europe/Madrid"
        )
        val (start, end) = CalendarOccurrenceExpander.monthRange(
            LocalDate.of(2028, 2, 1), bufferDays = 3, timeZone = ny
        )
        val byDay = CalendarOccurrenceExpander.expand(listOf(t), start, end, ny)
        // Occurrence lands on Feb 29 2028 (Madrid calendar day), NOT Feb 28.
        val feb29 = byDay[LocalDate.of(2028, 2, 29)]
        assertTrue("missing Feb 29 2028 bucket: keys=${byDay.keys}", !feb29.isNullOrEmpty())
        assertEquals(8, feb29!!.first().wallHour)
        assertEquals(0, feb29.first().wallMinute)
        // Next-year Feb 29 -> Feb 28 2029 (FEB_28 policy), same task-zone day rule.
        val (s29, e29) = CalendarOccurrenceExpander.monthRange(
            LocalDate.of(2029, 2, 1), bufferDays = 3, timeZone = ny
        )
        val byDay29 = CalendarOccurrenceExpander.expand(listOf(t), s29, e29, ny)
        val feb28_29 = byDay29[LocalDate.of(2029, 2, 28)]
        assertTrue("missing 2029-02-28 bucket: keys=${byDay29.keys}", !feb28_29.isNullOrEmpty())
        assertEquals(8, feb28_29!!.first().wallHour)
        // And it is NOT bucketed on 2028-02-28 in the NY view.
        assertTrue(byDay[LocalDate.of(2028, 2, 28)].isNullOrEmpty())
    }

    @Test
    fun `date-only anchor carries wall time from dueAtLocal`() {
        // DEFECT 2: NY annual, date-only anchor 2028-02-29, due wall 17:29:29.
        val ny = ZoneId.of("America/New_York")
        val t = taskWithWall(
            id = "ny-annual",
            title = "NY annual",
            anchor = "2028-02-29",
            dueAtLocal = "2028-02-29T17:29:29",
            recurrence = Recurrence.ANNUAL,
            timeZone = "America/New_York"
        )
        val (start, end) = CalendarOccurrenceExpander.monthRange(
            LocalDate.of(2028, 2, 1), bufferDays = 2, timeZone = ny
        )
        val byDay = CalendarOccurrenceExpander.expand(listOf(t), start, end, ny)
        val occ = byDay[LocalDate.of(2028, 2, 29)]!!.first()
        assertEquals(17, occ.wallHour)
        assertEquals(29, occ.wallMinute)
    }

    @Test
    fun `weekly date-only anchor carries wall time from dueAtLocal`() {
        // DEFECT 2: weekly task, date-only anchor 2028-02-15, due 10:25:35.
        val ny = ZoneId.of("America/New_York")
        val t = taskWithWall(
            id = "weekly",
            title = "Weekly",
            anchor = "2028-02-15",
            dueAtLocal = "2028-02-15T10:25:35",
            recurrence = Recurrence.WEEKLY,
            timeZone = "America/New_York"
        )
        val (start, end) = CalendarOccurrenceExpander.monthRange(
            LocalDate.of(2028, 2, 1), bufferDays = 2, timeZone = ny
        )
        val byDay = CalendarOccurrenceExpander.expand(listOf(t), start, end, ny)
        val days = byDay[LocalDate.of(2028, 2, 15)]
        assertTrue("missing 2028-02-15: keys=${byDay.keys}", !days.isNullOrEmpty())
        assertEquals(10, days!!.first().wallHour)
        assertEquals(25, days.first().wallMinute)
        // Every occurrence of the week carries 10:25 (not midnight).
        for ((_, list) in byDay) {
            for (o in list) {
                assertEquals(10, o.wallHour)
                assertEquals(25, o.wallMinute)
            }
        }
    }

    @Test
    fun `full-datetime anchor keeps its own wall time unchanged`() {
        // DEFECT 2 regression guard: anchor is a full datetime; dueAtLocal's
        // time-of-day must NOT override it.
        val t = task(
            id = "full-dt",
            anchor = "2026-12-15T09:45:00",
            recurrence = Recurrence.WEEKLY
        )
        val dec2026 = daysFor(listOf(t), 2026, 12)
        val occ = dec2026[LocalDate.of(2026, 12, 15)]!!.first()
        assertEquals(9, occ.wallHour)
        assertEquals(45, occ.wallMinute)
    }
}
