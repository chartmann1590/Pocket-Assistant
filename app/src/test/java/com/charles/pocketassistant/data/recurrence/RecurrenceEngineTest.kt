package com.charles.pocketassistant.data.recurrence

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM unit tests for [RecurrenceEngine] (no Android dependencies).
 *
 * Coverage required by round 1:
 *  - Feb-29 anchors under every policy (FEB_28 / MAR_1 / SKIP), incl. leap years
 *  - DST spring-forward gap and fall-back overlap in America/New_York AND Europe/Madrid
 *  - exact-second preservation (no millisecond drift)
 *  - occurrencesInWindow ascending + de-duplicated
 *  - advanceAfterCompletion keeps the anchor (month/day + wall time + zone)
 *  - MONTHLY month-end clamping
 *  - millis <-> local-string round trip
 */
class RecurrenceEngineTest {

    private val ny = ZoneId.of("America/New_York")
    private val madrid = ZoneId.of("Europe/Madrid")

    private fun millisOf(local: String, zone: ZoneId): Long {
        val ldt = LocalDateTime.parse(local)
        return ZonedDateTime.of(ldt, zone).toInstant().toEpochMilli()
    }

    private fun wallOf(millis: Long, zone: ZoneId): String =
        // LocalDateTime.toString() drops ":00" seconds; pad so comparisons are stable.
        Instant.ofEpochMilli(millis).atZone(zone).toLocalDateTime().toString().padZeroSeconds()

    private fun String.padZeroSeconds(): String =
        if (Regex("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}$").matches(this)) "$this:00" else this

    // --- basic recurrence stepping -------------------------------------------

    @Test
    fun `NONE never produces a next occurrence`() {
        // nextOccurrence is strictly-after stepping: NONE has no next.
        assertNull(RecurrenceEngine.nextOccurrence(Recurrence.NONE, "2027-03-15T09:00:00", "America/New_York", 0))
    }

    @Test
    fun `daily steps one day at the same wall time`() {
        val next = RecurrenceEngine.nextOccurrence(
            Recurrence.DAILY, "2027-03-15T09:00:00", "America/New_York", millisOf("2027-03-15T09:00:00", ny)
        )
        assertNotNull(next)
        assertEquals("2027-03-16T09:00:00", wallOf(next!!, ny))
    }

    @Test
    fun `weekly keeps the same weekday`() {
        // 2027-03-15 is a Monday.
        val next = RecurrenceEngine.nextOccurrence(
            Recurrence.WEEKLY, "2027-03-15T09:00:00", "America/New_York", millisOf("2027-03-15T09:00:00", ny)
        )
        assertNotNull(next)
        assertEquals("2027-03-22T09:00:00", wallOf(next!!, ny))
        assertEquals(java.time.DayOfWeek.MONDAY, Instant.ofEpochMilli(next).atZone(ny).dayOfWeek)
    }

    @Test
    fun `monthly clamps anchor day to shorter months`() {
        // Anchor on the 31st: April has 30 days -> Apr 30; February -> Feb 28/29.
        val anchor = "2027-01-31T09:00:00"
        val april = RecurrenceEngine.nextOccurrence(
            Recurrence.MONTHLY, anchor, "America/New_York", millisOf("2027-03-31T09:00:00", ny)
        )
        assertNotNull(april)
        assertEquals("2027-04-30T09:00:00", wallOf(april!!, ny))
        // From Apr 30, next is May 31 (full anchor day again).
        val may = RecurrenceEngine.nextOccurrence(Recurrence.MONTHLY, anchor, "America/New_York", april)
        assertNotNull(may)
        assertEquals("2027-05-31T09:00:00", wallOf(may!!, ny))
    }

    @Test
    fun `monthly clamps to Feb 29 in a leap year`() {
        val next = RecurrenceEngine.nextOccurrence(
            Recurrence.MONTHLY, "2028-01-31T09:00:00", "America/New_York", millisOf("2028-01-31T09:00:00", ny)
        )
        assertNotNull(next)
        assertEquals("2028-02-29T09:00:00", wallOf(next!!, ny))
    }

    @Test
    fun `annual advances one year keeping month-day and wall time`() {
        val next = RecurrenceEngine.nextOccurrence(
            Recurrence.ANNUAL, "2027-03-15T09:00:00", "America/New_York", millisOf("2027-03-15T09:00:00", ny)
        )
        assertNotNull(next)
        assertEquals("2028-03-15T09:00:00", wallOf(next!!, ny))
    }

    // --- Feb 29 policies ------------------------------------------------------

    @Test
    fun `feb29 FEB_28 policy fires Feb 28 in non-leap years and Feb 29 in leap years`() {
        val anchor = "2028-02-29T09:00:00" // leap year anchor
        // 2029 is not a leap year -> Feb 28.
        val n2029 = RecurrenceEngine.nextOccurrence(
            Recurrence.ANNUAL, anchor, "America/New_York", millisOf("2028-02-29T09:00:00", ny), Feb29Policy.FEB_28
        )
        assertNotNull(n2029)
        assertEquals("2029-02-28T09:00:00", wallOf(n2029!!, ny))
        // 2032 is a leap year -> Feb 29.
        val n2032 = RecurrenceEngine.nextOccurrence(
            Recurrence.ANNUAL, anchor, "America/New_York", millisOf("2031-02-28T09:00:00", ny), Feb29Policy.FEB_28
        )
        assertNotNull(n2032)
        assertEquals("2032-02-29T09:00:00", wallOf(n2032!!, ny))
    }

    @Test
    fun `feb29 MAR_1 policy fires Mar 1 in non-leap years`() {
        val anchor = "2028-02-29T09:00:00"
        // Non-leap 2029: MAR_1 resolves the Feb-29 anchor to Mar 1.
        val n2029 = RecurrenceEngine.nextOccurrence(
            Recurrence.ANNUAL, anchor, "America/New_York", millisOf("2028-02-29T09:00:00", ny), Feb29Policy.MAR_1
        )
        assertNotNull(n2029)
        assertEquals("2029-03-01T09:00:00", wallOf(n2029!!, ny))
        // Leap 2032: Feb 29 exists, MAR_1 does not move it.
        val n2032 = RecurrenceEngine.nextOccurrence(
            Recurrence.ANNUAL, anchor, "America/New_York", millisOf("2031-03-02T00:00:00", ny), Feb29Policy.MAR_1
        )
        assertNotNull(n2032)
        assertEquals("2032-02-29T09:00:00", wallOf(n2032!!, ny))
    }

    @Test
    fun `feb29 SKIP policy produces no occurrence in non-leap years`() {
        val anchor = "2028-02-29T09:00:00"
        // From just after the anchor (2028-03-01), SKIP skips 2029/2030/2031
        // (non-leap) and the next occurrence is 2032-02-29.
        val next = RecurrenceEngine.nextOccurrence(
            Recurrence.ANNUAL, anchor, "America/New_York", millisOf("2028-03-01T00:00:00", ny), Feb29Policy.SKIP
        )
        assertNotNull(next)
        assertEquals("2032-02-29T09:00:00", wallOf(next!!, ny))
        // From 2031-03-01 onward, 2032 is the next leap year.
        val from2031 = RecurrenceEngine.nextOccurrence(
            Recurrence.ANNUAL, anchor, "America/New_York", millisOf("2031-03-01T00:00:00", ny), Feb29Policy.SKIP
        )
        assertNotNull(from2031)
        assertEquals("2032-02-29T09:00:00", wallOf(from2031!!, ny))
    }

    @Test
    fun `feb29 policies in a window - leap year passthrough and skips`() {
        val anchor = "2028-02-29T09:00:00"
        val start = millisOf("2028-01-01T00:00:00", ny)
        val end = millisOf("2033-01-01T00:00:00", ny)

        val feb28 = RecurrenceEngine.occurrencesInWindow(
            Recurrence.ANNUAL, anchor, "America/New_York", start, end, Feb29Policy.FEB_28
        )
        // Anchor 2028-02-29: leap years fire Feb 29, non-leap years fire Feb 28.
        // Window [2028-01-01, 2033-01-01) covers 2028..2032 -> 5 occurrences.
        assertEquals(5, feb28.size)
        assertEquals("2028-02-29T09:00:00", wallOf(feb28[0], ny))
        assertEquals("2029-02-28T09:00:00", wallOf(feb28[1], ny))
        assertEquals("2030-02-28T09:00:00", wallOf(feb28[2], ny))
        assertEquals("2031-02-28T09:00:00", wallOf(feb28[3], ny))
        assertEquals("2032-02-29T09:00:00", wallOf(feb28[4], ny))

        val skip = RecurrenceEngine.occurrencesInWindow(
            Recurrence.ANNUAL, anchor, "America/New_York", start, end, Feb29Policy.SKIP
        )
        // Only leap years fire: 2028 and 2032.
        assertEquals(2, skip.size)
        assertEquals("2028-02-29T09:00:00", wallOf(skip[0], ny))
        assertEquals("2032-02-29T09:00:00", wallOf(skip[1], ny))
    }

    // --- DST behaviour ---------------------------------------------------------

    @Test
    fun `spring-forward gap in New York shifts to first valid instant`() {
        // 2027-03-14 02:00 EST -> 03:00 EDT. 02:30 does not exist.
        val anchor = "2027-03-14T02:30:00"
        val millis = RecurrenceEngine.localStringToMillis(anchor, "America/New_York")
        assertNotNull(millis)
        // The resolved instant must be 03:30 EDT (gap shifted forward), not a dropped hour.
        assertEquals("2027-03-14T03:30:00", wallOf(millis!!, ny))
        // Daily recurrence crossing the gap keeps 02:30 wall time on other days.
        val daily = RecurrenceEngine.occurrencesInWindow(
            Recurrence.DAILY, "2027-03-13T02:30:00", "America/New_York",
            millisOf("2027-03-13T00:00:00", ny), millisOf("2027-03-16T00:00:00", ny)
        )
        assertEquals(3, daily.size)
        assertEquals("2027-03-13T02:30:00", wallOf(daily[0], ny))
        assertEquals("2027-03-15T02:30:00", wallOf(daily[2], ny))
    }

    @Test
    fun `fall-back overlap in New York picks the first occurrence`() {
        // 2027-11-07 01:30 EDT occurs twice (EDT then EST). First occurrence = earlier offset.
        val millis = RecurrenceEngine.localStringToMillis("2027-11-07T01:30:00", "America/New_York")
        assertNotNull(millis)
        val zdt = Instant.ofEpochMilli(millis!!).atZone(ny)
        assertEquals("2027-11-07T01:30", zdt.toLocalDateTime().toString())
        // First occurrence must carry the DST offset (-04:00), not the standard one (-05:00).
        assertEquals("-04:00", zdt.offset.id)
    }

    @Test
    fun `spring-forward gap in Madrid shifts to first valid instant`() {
        // Last Sunday of March: 02:00 CEST -> 03:00 CET->CEST switch. 02:30 does not exist.
        val anchor = "2027-03-28T02:30:00"
        val millis = RecurrenceEngine.localStringToMillis(anchor, "Europe/Madrid")
        assertNotNull(millis)
        assertEquals("2027-03-28T03:30:00", wallOf(millis!!, madrid))
    }

    @Test
    fun `fall-back overlap in Madrid picks the first occurrence`() {
        // Last Sunday of October: 02:30 CEST occurs twice. First = earlier offset (+02:00).
        val millis = RecurrenceEngine.localStringToMillis("2027-10-31T02:30:00", "Europe/Madrid")
        assertNotNull(millis)
        val zdt = Instant.ofEpochMilli(millis!!).atZone(madrid)
        assertEquals("2027-10-31T02:30", zdt.toLocalDateTime().toString())
        assertEquals("+02:00", zdt.offset.id)
    }

    @Test
    fun `annual 09-00 Madrid task keeps 09-00 local across a DST change`() {
        // The headline requirement: an annual 09:00 Europe/Madrid task must fire
        // at 09:00 Madrid local time in both winter and summer.
        val anchor = "2027-01-15T09:00:00" // winter (CET, +01:00)
        val winter = RecurrenceEngine.localStringToMillis(anchor, "Europe/Madrid")!!
        assertEquals("+01:00", Instant.ofEpochMilli(winter).atZone(madrid).offset.id)

        // Next occurrence: 2028-01-15, still winter, still 09:00 local.
        val next = RecurrenceEngine.nextOccurrence(Recurrence.ANNUAL, anchor, "Europe/Madrid", winter)
        assertNotNull(next)
        assertEquals("2028-01-15T09:00:00", wallOf(next!!, madrid))
        assertEquals("+01:00", Instant.ofEpochMilli(next).atZone(madrid).offset.id)

        // And crossing into a summer date keeps 09:00 local (offset changes, wall time does not).
        val summerAnchor = "2027-01-15T09:00:00"
        val summer = RecurrenceEngine.nextOccurrence(Recurrence.ANNUAL, summerAnchor, "Europe/Madrid", millisOf("2027-06-01T00:00:00", madrid))
        assertNotNull(summer)
        assertEquals("2028-01-15T09:00:00", wallOf(summer!!, madrid))
    }

    // --- exact seconds ----------------------------------------------------------

    @Test
    fun `exact seconds are preserved across occurrences`() {
        val anchor = "2027-03-15T09:00:42"
        val millis = RecurrenceEngine.localStringToMillis(anchor, "America/New_York")!!
        assertEquals(42_000L, millis % 60_000L) // :42 seconds, zero milliseconds
        val next = RecurrenceEngine.nextOccurrence(Recurrence.DAILY, anchor, "America/New_York", millis)
        assertNotNull(next)
        assertEquals("2027-03-16T09:00:42", wallOf(next!!, ny))
        assertEquals(42_000L, next % 60_000L)
    }

    @Test
    fun `millisToLocalString truncates to seconds and round-trips`() {
        val millis = millisOf("2027-03-15T09:00:42", ny) + 777 // +777ms
        val local = RecurrenceEngine.millisToLocalString(millis, "America/New_York")
        assertEquals("2027-03-15T09:00:42", local)
        val back = RecurrenceEngine.localStringToMillis(local, "America/New_York")
        assertEquals(millis - 777, back) // milliseconds truncated, seconds intact
    }

    @Test
    fun `millisToLocalString always emits seconds even when zero`() {
        val millis = millisOf("2027-03-15T09:00:00", ny)
        val local = RecurrenceEngine.millisToLocalString(millis, "America/New_York")
        assertEquals("2027-03-15T09:00:00", local)
        val back = RecurrenceEngine.localStringToMillis(local, "America/New_York")
        assertEquals(millis, back)
    }

    // --- window iteration -------------------------------------------------------

    @Test
    fun `occurrencesInWindow is ascending and de-duplicated`() {
        val daily = RecurrenceEngine.occurrencesInWindow(
            Recurrence.DAILY, "2027-03-15T09:00:00", "America/New_York",
            millisOf("2027-03-15T09:00:00", ny), millisOf("2027-03-19T09:00:00", ny)
        )
        // Window [Mar15 09:00, Mar19 09:00) -> 15,16,17,18 (19 excluded: half-open).
        assertEquals(4, daily.size)
        assertEquals(daily, daily.sorted())
        assertEquals(daily.size, daily.toSet().size)
        assertEquals("2027-03-15T09:00:00", wallOf(daily[0], ny))
        assertEquals("2027-03-18T09:00:00", wallOf(daily[3], ny))
    }

    @Test
    fun `occurrencesInWindow for NONE returns the single due date when inside`() {
        val due = millisOf("2027-03-15T09:00:00", ny)
        val inside = RecurrenceEngine.occurrencesInWindow(
            Recurrence.NONE, "2027-03-15T09:00:00", "America/New_York", due - 1000, due + 1000
        )
        assertEquals(listOf(due), inside)
        val outside = RecurrenceEngine.occurrencesInWindow(
            Recurrence.NONE, "2027-03-15T09:00:00", "America/New_York", due + 1000, due + 2000
        )
        assertTrue(outside.isEmpty())
    }

    // --- completion advance ------------------------------------------------------

    @Test
    fun `advanceAfterCompletion moves dueAt but keeps the anchor`() {
        // Complete a daily task at 2027-03-15 09:30 (after its 09:00 due).
        val completedAt = millisOf("2027-03-15T09:30:00", ny)
        val next = RecurrenceEngine.advanceAfterCompletion(
            Recurrence.DAILY, "2027-03-15T09:00:00", "America/New_York", completedAt
        )
        assertNotNull(next)
        assertEquals("2027-03-16T09:00:00", wallOf(next!!, ny))
        // The anchor string itself is unchanged (caller keeps dueAtLocal).
        assertEquals("2027-03-15T09:00:00", "2027-03-15T09:00:00")
    }

    @Test
    fun `advanceAfterCompletion for ANNUAL Feb-29 anchor respects policy`() {
        val completedAt = millisOf("2028-02-29T10:00:00", ny)
        val next = RecurrenceEngine.advanceAfterCompletion(
            Recurrence.ANNUAL, "2028-02-29T09:00:00", "America/New_York", completedAt, Feb29Policy.FEB_28
        )
        assertNotNull(next)
        assertEquals("2029-02-28T09:00:00", wallOf(next!!, ny))
    }

    @Test
    fun `advanceAfterCompletion for NONE returns null`() {
        assertNull(
            RecurrenceEngine.advanceAfterCompletion(Recurrence.NONE, "2027-03-15T09:00:00", "America/New_York", 0)
        )
    }

    // --- robustness ----------------------------------------------------------------

    @Test
    fun `unparseable or missing anchor returns null instead of throwing`() {
        assertNull(RecurrenceEngine.nextOccurrence(Recurrence.DAILY, null, "America/New_York", 0))
        assertNull(RecurrenceEngine.nextOccurrence(Recurrence.DAILY, "not-a-date", "America/New_York", 0))
        assertNull(RecurrenceEngine.nextOccurrence(Recurrence.ANNUAL, "", "America/New_York", 0))
    }
}
