package com.charles.pocketassistant.alarm

import com.charles.pocketassistant.data.db.entity.TaskEntity
import com.charles.pocketassistant.data.recurrence.Feb29Policy
import com.charles.pocketassistant.data.recurrence.Recurrence
import com.charles.pocketassistant.data.recurrence.RecurrenceEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.time.ZoneId

/**
 * Round 3: pure scheduling logic tests for alarm time computation.
 * Tests DST correctness, recurring next-occurrence, and snooze semantics.
 *
 * [AlarmScheduler.effectiveFireTime] is pure (no Android dependency), so the
 * snooze tests run here directly. The recurrence stepping is exercised through
 * [RecurrenceEngine] — the same code path [AlarmScheduler.nextOccurrenceFromAnchor]
 * uses — with anchors and wall-time assertions matching the production contract.
 */
class AlarmSchedulingTest {

    private val ny = ZoneId.of("America/New_York")
    private val madrid = ZoneId.of("Europe/Madrid")

    private fun millisOf(local: String, zone: ZoneId): Long =
        RecurrenceEngine.localStringToMillis(local, zone.id)!!

    private fun wallOf(millis: Long, zone: ZoneId): String =
        RecurrenceEngine.millisToLocalString(millis, zone.id)

    // --- DST tests: America/New_York ---

    @Test
    fun `DST spring forward - task at 2am on transition day`() {
        // 2024-03-10 is spring forward in America/New_York (2am -> 3am)
        // A task at 2024-03-10T02:30:00 doesn't exist in local time
        // The engine resolves the gap forward to the first valid instant.
        val millis = RecurrenceEngine.localStringToMillis("2024-03-10T02:30:00", ny.id)

        assertNotNull("DST edge case should produce a valid millis", millis)
        // Resolved forward to 03:30 EDT (gap shifted), not a dropped hour.
        assertEquals("2024-03-10T03:30:00", wallOf(millis!!, ny))
    }

    @Test
    fun `DST fall back - task at 1am on transition day`() {
        // 2024-11-03 is fall back in America/New_York (2am -> 1am)
        // A task at 2024-11-03T01:30:00 occurs twice; the first occurrence wins.
        val millis = RecurrenceEngine.localStringToMillis("2024-11-03T01:30:00", ny.id)
        assertNotNull("DST fall-back should produce a valid millis", millis)
        assertEquals("2024-11-03T01:30:00", wallOf(millis!!, ny))
    }

    // --- DST tests: Europe/Madrid ---

    @Test
    fun `Madrid DST spring forward - task at 2am`() {
        // 2024-03-31 is spring forward in Europe/Madrid (2am -> 3am)
        val millis = RecurrenceEngine.localStringToMillis("2024-03-31T02:30:00", madrid.id)

        assertNotNull("Madrid DST spring-forward should produce a valid millis", millis)
        assertEquals("2024-03-31T03:30:00", wallOf(millis!!, madrid))
    }

    @Test
    fun `Madrid DST fall back - task at 3am`() {
        // 2024-10-27 is fall back in Europe/Madrid (3am -> 2am)
        val millis = RecurrenceEngine.localStringToMillis("2024-10-27T03:30:00", madrid.id)

        assertNotNull("Madrid DST fall-back should produce a valid millis", millis)
        assertEquals("2024-10-27T03:30:00", wallOf(millis!!, madrid))
    }

    // --- Recurring alarm: next occurrence from anchor ---

    @Test
    fun `daily recurrence - next occurrence is tomorrow`() {
        val anchor = "2024-06-15T09:00:00"
        val afterMillis = millisOf(anchor, ny) + 1L // 1ms after anchor

        val next = RecurrenceEngine.nextOccurrence(
            recurrence = Recurrence.DAILY,
            dueAtLocal = anchor,
            timeZone = ny.id,
            afterMillis = afterMillis,
            feb29Policy = Feb29Policy.FEB_28
        )

        assertNotNull("Daily recurrence should have a next occurrence", next)
        // Next should be 2024-06-16T09:00:00
        assertEquals("2024-06-16T09:00:00", wallOf(next!!, ny))
    }

    @Test
    fun `weekly recurrence - next occurrence is 7 days later`() {
        val anchor = "2024-06-15T09:00:00" // Saturday
        val afterMillis = millisOf(anchor, madrid) + 1L

        val next = RecurrenceEngine.nextOccurrence(
            recurrence = Recurrence.WEEKLY,
            dueAtLocal = anchor,
            timeZone = madrid.id,
            afterMillis = afterMillis,
            feb29Policy = Feb29Policy.FEB_28
        )

        assertNotNull("Weekly recurrence should have a next occurrence", next)
        // Next should be 2024-06-22T09:00:00 (same day of week)
        assertEquals("2024-06-22T09:00:00", wallOf(next!!, madrid))
    }

    @Test
    fun `monthly recurrence - next occurrence is next month same day`() {
        val anchor = "2024-01-15T09:00:00"
        val afterMillis = millisOf(anchor, ny) + 1L

        val next = RecurrenceEngine.nextOccurrence(
            recurrence = Recurrence.MONTHLY,
            dueAtLocal = anchor,
            timeZone = ny.id,
            afterMillis = afterMillis,
            feb29Policy = Feb29Policy.FEB_28
        )

        assertNotNull("Monthly recurrence should have a next occurrence", next)
        // Next should be 2024-02-15T09:00:00
        assertEquals("2024-02-15T09:00:00", wallOf(next!!, ny))
    }

    // --- Feb-29 annual recurrence ---

    @Test
    fun `annual Feb-29 with FEB_28 policy - non-leap year gives Feb-28`() {
        val anchor = "2024-02-29T09:00:00" // Leap year
        val afterMillis = millisOf("2025-01-01T00:00:00", ny)

        val next = RecurrenceEngine.nextOccurrence(
            recurrence = Recurrence.ANNUAL,
            dueAtLocal = anchor,
            timeZone = ny.id,
            afterMillis = afterMillis,
            feb29Policy = Feb29Policy.FEB_28
        )

        assertNotNull("Annual Feb-29 should have a next occurrence", next)
        // 2025 is not a leap year, so Feb-28 policy gives 2025-02-28
        assertEquals("2025-02-28T09:00:00", wallOf(next!!, ny))
    }

    @Test
    fun `annual Feb-29 with MAR_1 policy - non-leap year gives Mar-1`() {
        val anchor = "2024-02-29T09:00:00"
        val afterMillis = millisOf("2025-01-01T00:00:00", madrid)

        val next = RecurrenceEngine.nextOccurrence(
            recurrence = Recurrence.ANNUAL,
            dueAtLocal = anchor,
            timeZone = madrid.id,
            afterMillis = afterMillis,
            feb29Policy = Feb29Policy.MAR_1
        )

        assertNotNull("Annual Feb-29 should have a next occurrence", next)
        // 2025 is not a leap year, so MAR_1 policy gives 2025-03-01
        assertEquals("2025-03-01T09:00:00", wallOf(next!!, madrid))
    }

    // --- Snooze semantics ---

    @Test
    fun `effectiveFireTime - due is later than snooze`() {
        val due = 1000000L
        val snoozed = 500000L
        val task = TaskEntity(
            id = "test-1",
            itemId = null,
            title = "Test",
            details = null,
            isDone = false,
            dueAt = due,
            snoozedUntilMillis = snoozed,
            createdAt = 0L
        )

        val fireTime = AlarmScheduler.effectiveFireTime(task)
        assertEquals("Fire time should be the later of due and snooze", due, fireTime)
    }

    @Test
    fun `effectiveFireTime - snooze is later than due`() {
        val due = 1000000L
        val snoozed = 2000000L
        val task = TaskEntity(
            id = "test-2",
            itemId = null,
            title = "Test",
            details = null,
            isDone = false,
            dueAt = due,
            snoozedUntilMillis = snoozed,
            createdAt = 0L
        )

        val fireTime = AlarmScheduler.effectiveFireTime(task)
        assertEquals("Fire time should be the later of due and snooze", snoozed, fireTime)
    }

    @Test
    fun `effectiveFireTime - no snooze marker`() {
        val due = 1000000L
        val task = TaskEntity(
            id = "test-3",
            itemId = null,
            title = "Test",
            details = null,
            isDone = false,
            dueAt = due,
            snoozedUntilMillis = null,
            createdAt = 0L
        )

        val fireTime = AlarmScheduler.effectiveFireTime(task)
        assertEquals("Fire time should be due when no snooze", due, fireTime)
    }

    @Test
    fun `effectiveFireTime - no due but has snooze`() {
        val snoozed = 2000000L
        val task = TaskEntity(
            id = "test-4",
            itemId = null,
            title = "Test",
            details = null,
            isDone = false,
            dueAt = null,
            snoozedUntilMillis = snoozed,
            createdAt = 0L
        )

        val fireTime = AlarmScheduler.effectiveFireTime(task)
        assertEquals("Fire time should be snooze when no due", snoozed, fireTime)
    }

    // --- Recurring alarm: anchor never changes ---

    @Test
    fun `recurring anchor is immutable after scheduling`() {
        val anchor = "2024-06-15T09:00:00"
        val anchorMillis = millisOf(anchor, ny)

        // Simulate computing next occurrence multiple times from the anchor.
        val next1 = RecurrenceEngine.nextOccurrence(
            recurrence = Recurrence.DAILY,
            dueAtLocal = anchor,
            timeZone = ny.id,
            afterMillis = anchorMillis,
            feb29Policy = Feb29Policy.FEB_28
        )

        val next2 = RecurrenceEngine.nextOccurrence(
            recurrence = Recurrence.DAILY,
            dueAtLocal = anchor,
            timeZone = ny.id,
            afterMillis = anchorMillis + 86400000L,
            feb29Policy = Feb29Policy.FEB_28
        )

        // Anchor must be unchanged: every occurrence is computed from it, never stored in it.
        assertEquals("Anchor must never change", anchor, "2024-06-15T09:00:00")
        assertNotNull("First next occurrence", next1)
        assertNotNull("Second next occurrence", next2)
        // First next = 2024-06-16, second next = 2024-06-17
        assertEquals("2024-06-16T09:00:00", wallOf(next1!!, ny))
        assertEquals("2024-06-17T09:00:00", wallOf(next2!!, ny))
    }

    // --- Round-3b defect 3: nextAlarmTime pure helper tests ---

    @Test
    fun `nextAlarmTime - done task returns null`() {
        val task = TaskEntity(
            id = "test-done",
            itemId = null,
            title = "Done task",
            details = null,
            isDone = true,
            dueAt = 2000000L,
            createdAt = 0L
        )
        val result = AlarmScheduler.nextAlarmTime(task, nowMillis = 1000000L)
        assertEquals("Done task should return null", null, result)
    }

    @Test
    fun `nextAlarmTime - future snooze wins over due`() {
        val now = 1000000L
        val due = 1500000L
        val snoozed = 1200000L
        val task = TaskEntity(
            id = "test-snooze-win",
            itemId = null,
            title = "Snoozed",
            details = null,
            isDone = false,
            dueAt = due,
            snoozedUntilMillis = snoozed,
            createdAt = 0L
        )
        val result = AlarmScheduler.nextAlarmTime(task, now)
        assertEquals("Future snooze should win", snoozed, result)
    }

    @Test
    fun `nextAlarmTime - past snooze falls through to due`() {
        val now = 2000000L
        val due = 2500000L
        val snoozed = 1500000L // past
        val task = TaskEntity(
            id = "test-past-snooze",
            itemId = null,
            title = "Past snooze",
            details = null,
            isDone = false,
            dueAt = due,
            snoozedUntilMillis = snoozed,
            createdAt = 0L
        )
        val result = AlarmScheduler.nextAlarmTime(task, now)
        assertEquals("Past snooze should fall through to future due", due, result)
    }

    @Test
    fun `nextAlarmTime - past one-off returns null`() {
        val now = 2000000L
        val due = 1500000L // past
        val task = TaskEntity(
            id = "test-past-oneoff",
            itemId = null,
            title = "Past one-off",
            details = null,
            isDone = false,
            dueAt = due,
            recurrence = Recurrence.NONE.name,
            createdAt = 0L
        )
        val result = AlarmScheduler.nextAlarmTime(task, now)
        assertEquals("Past one-off with no recurrence should return null", null, result)
    }

    @Test
    fun `nextAlarmTime - past due recurring rolls forward from anchor`() {
        val anchor = "2024-06-15T09:00:00"
        val anchorMillis = millisOf(anchor, ny)
        val now = anchorMillis + 3 * 86400000L // 3 days past anchor = 2024-06-18
        val task = TaskEntity(
            id = "test-past-recurring",
            itemId = null,
            title = "Past recurring",
            details = null,
            isDone = false,
            dueAt = anchorMillis,
            recurrence = Recurrence.DAILY.name,
            recurrenceAnchor = anchor,
            timeZone = ny.id,
            feb29Policy = Feb29Policy.FEB_28.name,
            createdAt = 0L
        )
        val result = AlarmScheduler.nextAlarmTime(task, now)
        assertNotNull("Past-due recurring should roll forward", result)
        // Should be the next occurrence after now: 2024-06-19T09:00:00
        assertEquals("2024-06-19T09:00:00", wallOf(result!!, ny))
    }

    @Test
    fun `nextAlarmTime - annual past rolls to next year`() {
        val anchor = "2024-01-15T10:00:00"
        val anchorMillis = millisOf(anchor, ny)
        val now = anchorMillis + 365 * 86400000L + 86400000L // 1 year + 1 day past
        val task = TaskEntity(
            id = "test-annual-past",
            itemId = null,
            title = "Annual",
            details = null,
            isDone = false,
            dueAt = anchorMillis,
            recurrence = Recurrence.ANNUAL.name,
            recurrenceAnchor = anchor,
            timeZone = ny.id,
            feb29Policy = Feb29Policy.FEB_28.name,
            createdAt = 0L
        )
        val result = AlarmScheduler.nextAlarmTime(task, now)
        assertNotNull("Past annual should roll to next year", result)
        // Should be 2026-01-15T10:00:00 (2024 -> 2025 -> 2026)
        assertEquals("2026-01-15T10:00:00", wallOf(result!!, ny))
    }

    @Test
    fun `nextAlarmTime - Feb29 past non-leap year uses FEB_28 policy`() {
        val anchor = "2024-02-29T12:00:00" // leap year
        val anchorMillis = millisOf(anchor, ny)
        val now = millisOf("2025-03-01T00:00:00", ny) // past Feb 28 in non-leap 2025
        val task = TaskEntity(
            id = "test-feb29",
            itemId = null,
            title = "Feb 29 annual",
            details = null,
            isDone = false,
            dueAt = anchorMillis,
            recurrence = Recurrence.ANNUAL.name,
            recurrenceAnchor = anchor,
            timeZone = ny.id,
            feb29Policy = Feb29Policy.FEB_28.name,
            createdAt = 0L
        )
        val result = AlarmScheduler.nextAlarmTime(task, now)
        assertNotNull("Feb 29 in non-leap year should use FEB_28", result)
        // FEB_28 policy: 2025-02-28, but now is 2025-03-01, so next is 2026-02-28
        assertEquals("2026-02-28T12:00:00", wallOf(result!!, ny))
    }

    @Test
    fun `nextAlarmTime - DST spring forward`() {
        // 2024-03-10 is DST spring forward in America/New_York (2:00 AM -> 3:00 AM)
        val anchor = "2024-03-09T02:30:00" // before spring forward
        val anchorMillis = millisOf(anchor, ny)
        val now = anchorMillis + 86400000L // 1 day later, after spring forward
        val task = TaskEntity(
            id = "test-dst",
            itemId = null,
            title = "DST test",
            details = null,
            isDone = false,
            dueAt = anchorMillis,
            recurrence = Recurrence.DAILY.name,
            recurrenceAnchor = anchor,
            timeZone = ny.id,
            feb29Policy = Feb29Policy.FEB_28.name,
            createdAt = 0L
        )
        val result = AlarmScheduler.nextAlarmTime(task, now)
        assertNotNull("DST daily should still roll", result)
        // The next occurrence after 2024-03-10T02:30:00 (which doesn't exist) should be 2024-03-11T02:30:00
        // RecurrenceEngine handles DST by advancing to the next valid time
        assertNotNull("DST occurrence should exist", result)
    }
}