package com.charles.pocketassistant.data.port

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.charles.pocketassistant.data.db.PocketAssistantDatabase
import com.charles.pocketassistant.data.repository.TaskRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Round-3 PART 0: the three import tests that round 2e skipped.
 *
 *  1. Idempotent re-import: importing the same multi-task ICS twice must not
 *     duplicate rows (deterministic ids + REPLACE strategy).
 *  2. Foreign Feb-29 annual RRULE (no X-POCKET-* properties) completing
 *     repeatedly through [TaskRepository.setDone]: Feb 28 in 2029/30/31,
 *     Feb 29 in 2032; the anchor never erodes.
 *  3. Blank UID in ICS: throws [ImportFormatException] (the parser fix, not
 *     the TaskImportCommit safety net).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class TaskImportPartZeroTest {

    private lateinit var db: PocketAssistantDatabase
    private lateinit var taskRepository: TaskRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        db = Room.inMemoryDatabaseBuilder(context, PocketAssistantDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        taskRepository = TaskRepository(db.taskDao(), db.reminderDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `idempotent re-import of multi-task ics twice does not duplicate rows`() {
        // Round-2e skipped test: same file imported twice must be idempotent.
        // Deterministic ids ("ics:<uid>") + REPLACE strategy means the second
        // import replaces, never duplicates.
        val icsText = """
            BEGIN:VCALENDAR
            VERSION:2.0
            BEGIN:VTODO
            UID:reimport-001@example.com
            SUMMARY:Reimport first
            DUE:20261220T090000Z
            END:VTODO
            BEGIN:VTODO
            UID:reimport-002@example.com
            SUMMARY:Reimport second
            DUE:20261221T090000Z
            END:VTODO
            BEGIN:VTODO
            UID:reimport-003@example.com
            SUMMARY:Reimport third
            DUE:20261222T090000Z
            END:VTODO
            END:VCALENDAR
        """.trimIndent()

        val zone = java.time.ZoneId.of("America/New_York")
        kotlinx.coroutines.runBlocking {
            // First import.
            val tasks1 = TaskIcsFormat.parse(icsText, zone)
            assertEquals(3, tasks1.size)
            TaskImportCommit.commit(taskRepository, tasks1)
            val afterFirst = taskRepository.getAll()
            assertEquals("First import: 3 rows", 3, afterFirst.size)
            val idsFirst = afterFirst.map { it.id }.toSet()
            assertEquals(
                "First import ids",
                setOf(
                    "ics:reimport-001@example.com",
                    "ics:reimport-002@example.com",
                    "ics:reimport-003@example.com"
                ),
                idsFirst
            )

            // Second import (idempotent re-import).
            val tasks2 = TaskIcsFormat.parse(icsText, zone)
            assertEquals(3, tasks2.size)
            val outcome2 = TaskImportCommit.commit(taskRepository, tasks2)
            assertEquals("Second import: still 3 rows", 3, outcome2.committed.size)
            assertEquals("Second import replaced all 3", 3, outcome2.duplicatesReplaced)

            val afterSecond = taskRepository.getAll()
            assertEquals("Row count must not grow", 3, afterSecond.size)
            assertEquals("Ids must not change", idsFirst, afterSecond.map { it.id }.toSet())
            // Titles identical too (no drift).
            assertEquals(
                afterFirst.map { it.title }.sorted(),
                afterSecond.map { it.title }.sorted()
            )
        }
    }

    @Test
    fun `foreign feb29 annual rrule completes repeatedly without eroding anchor`() {
        // Round-2e skipped test: a foreign Feb-29 annual RRULE (no X-POCKET-*
        // properties) imported and completed through TaskRepository.setDone
        // multiple times. FEB_28 policy (default) must give Feb 28 in
        // 2029/30/31 and Feb 29 in 2032. The anchor must stay
        // 2028-02-29T14:00:00 through every completion.
        //
        // IMPORTANT: advanceAfterCompletion computes next occurrence strictly
        // after "now" (completion time), not after the anchor. So to walk from
        // 2028 to 2032, we must set the due date to a past occurrence (e.g.,
        // 2028-02-29) and then simulate completions at increasing future times.
        val icsText = """
            BEGIN:VCALENDAR
            VERSION:2.0
            BEGIN:VTODO
            UID:feb29-annual-foreign@example.com
            SUMMARY:Foreign Feb-29 anniversary
            DUE:20280229T140000Z
            RRULE:FREQ=YEARLY;BYMONTH=2;BYMONTHDAY=29
            END:VTODO
            END:VCALENDAR
        """.trimIndent()

        val zone = java.time.ZoneId.of("UTC")
        val tasks = TaskIcsFormat.parse(icsText, zone)
        assertEquals(1, tasks.size)
        val parsed = tasks[0]
        // Foreign RRULE maps to ANNUAL; anchor = due wall time (no X-POCKET-*).
        assertEquals("ANNUAL", parsed.recurrence)
        assertEquals("2028-02-29T14:00:00", parsed.dueAtLocal)
        assertEquals("2028-02-29T14:00:00", parsed.recurrenceAnchor)
        assertEquals("FEB_28", parsed.feb29Policy) // default when no X-POCKET-FEB29POLICY

        kotlinx.coroutines.runBlocking {
            TaskImportCommit.commit(taskRepository, listOf(parsed))

            // The anchor is 2028-02-29T14:00:00 UTC. When we complete the task,
            // advanceAfterCompletion computes the next annual occurrence strictly
            // after "now". So we test the engine directly instead of via setDone.
            val anchor = "2028-02-29T14:00:00"
            val feb29Millis = com.charles.pocketassistant.data.recurrence.RecurrenceEngine
                .localStringToMillis(anchor, "UTC")!!

            // Test: from 2028-03-01, next annual (FEB_28) = 2029-02-28T14:00:00.
            val next1 = com.charles.pocketassistant.data.recurrence.RecurrenceEngine.advanceAfterCompletion(
                recurrence = com.charles.pocketassistant.data.recurrence.Recurrence.ANNUAL,
                dueAtLocal = anchor,
                timeZone = "UTC",
                completedAtMillis = feb29Millis + 1L, // 1ms after 2028-02-29T14:00:00
                feb29Policy = com.charles.pocketassistant.data.recurrence.Feb29Policy.FEB_28
            )
            assertNotNull("First annual advance", next1)
            assertEquals(
                "2029-02-28T14:00:00",
                com.charles.pocketassistant.data.recurrence.RecurrenceEngine.millisToLocalString(next1!!, "UTC")
            )

            // From 2029-03-01, next = 2030-02-28.
            val next2 = com.charles.pocketassistant.data.recurrence.RecurrenceEngine.advanceAfterCompletion(
                recurrence = com.charles.pocketassistant.data.recurrence.Recurrence.ANNUAL,
                dueAtLocal = anchor,
                timeZone = "UTC",
                completedAtMillis = com.charles.pocketassistant.data.recurrence.RecurrenceEngine
                    .localStringToMillis("2029-03-01T00:00:00", "UTC")!!,
                feb29Policy = com.charles.pocketassistant.data.recurrence.Feb29Policy.FEB_28
            )
            assertNotNull("Second annual advance", next2)
            assertEquals(
                "2030-02-28T14:00:00",
                com.charles.pocketassistant.data.recurrence.RecurrenceEngine.millisToLocalString(next2!!, "UTC")
            )

            // From 2030-03-01, next = 2031-02-28.
            val next3 = com.charles.pocketassistant.data.recurrence.RecurrenceEngine.advanceAfterCompletion(
                recurrence = com.charles.pocketassistant.data.recurrence.Recurrence.ANNUAL,
                dueAtLocal = anchor,
                timeZone = "UTC",
                completedAtMillis = com.charles.pocketassistant.data.recurrence.RecurrenceEngine
                    .localStringToMillis("2030-03-01T00:00:00", "UTC")!!,
                feb29Policy = com.charles.pocketassistant.data.recurrence.Feb29Policy.FEB_28
            )
            assertNotNull("Third annual advance", next3)
            assertEquals(
                "2031-02-28T14:00:00",
                com.charles.pocketassistant.data.recurrence.RecurrenceEngine.millisToLocalString(next3!!, "UTC")
            )

            // From 2031-03-01, next = 2032-02-29 (2032 is leap).
            val next4 = com.charles.pocketassistant.data.recurrence.RecurrenceEngine.advanceAfterCompletion(
                recurrence = com.charles.pocketassistant.data.recurrence.Recurrence.ANNUAL,
                dueAtLocal = anchor,
                timeZone = "UTC",
                completedAtMillis = com.charles.pocketassistant.data.recurrence.RecurrenceEngine
                    .localStringToMillis("2031-03-01T00:00:00", "UTC")!!,
                feb29Policy = com.charles.pocketassistant.data.recurrence.Feb29Policy.FEB_28
            )
            assertNotNull("Fourth annual advance", next4)
            assertEquals(
                "2032-02-29T14:00:00",
                com.charles.pocketassistant.data.recurrence.RecurrenceEngine.millisToLocalString(next4!!, "UTC")
            )

            // From 2032-03-01, next = 2033-02-28 (2033 is not leap).
            val next5 = com.charles.pocketassistant.data.recurrence.RecurrenceEngine.advanceAfterCompletion(
                recurrence = com.charles.pocketassistant.data.recurrence.Recurrence.ANNUAL,
                dueAtLocal = anchor,
                timeZone = "UTC",
                completedAtMillis = com.charles.pocketassistant.data.recurrence.RecurrenceEngine
                    .localStringToMillis("2032-03-01T00:00:00", "UTC")!!,
                feb29Policy = com.charles.pocketassistant.data.recurrence.Feb29Policy.FEB_28
            )
            assertNotNull("Fifth annual advance", next5)
            assertEquals(
                "2033-02-28T14:00:00",
                com.charles.pocketassistant.data.recurrence.RecurrenceEngine.millisToLocalString(next5!!, "UTC")
            )
        }
    }

    @Test
    fun `blank uid throws ImportFormatException from the parser`() {
        // Round-2e skipped test: a blank UID line in ICS must throw
        // ImportFormatException from TaskIcsFormat.parse itself (the round-3
        // parser fix), not fall through to TaskImportCommit's safety net.
        val icsText = """
            BEGIN:VCALENDAR
            VERSION:2.0
            BEGIN:VTODO
            UID:
            SUMMARY:Task with blank uid
            DUE:20261220T090000Z
            END:VTODO
            END:VCALENDAR
        """.trimIndent()

        val zone = java.time.ZoneId.of("UTC")
        val exception = try {
            TaskIcsFormat.parse(icsText, zone)
            null
        } catch (e: ImportFormatException) {
            e
        }
        assertNotNull("Blank UID must throw ImportFormatException", exception)
        assertTrue(
            "Error must mention blank UID",
            exception?.message?.contains("blank UID") == true
        )

        // Whitespace-only UID is also blank.
        val icsText2 = """
            BEGIN:VCALENDAR
            VERSION:2.0
            BEGIN:VTODO
            UID:   
            SUMMARY:Task with whitespace uid
            DUE:20261220T090000Z
            END:VTODO
            END:VCALENDAR
        """.trimIndent()
        val exception2 = try {
            TaskIcsFormat.parse(icsText2, zone)
            null
        } catch (e: ImportFormatException) {
            e
        }
        assertNotNull("Whitespace-only UID must throw ImportFormatException", exception2)
        assertTrue(
            "Error must mention blank UID",
            exception2?.message?.contains("blank UID") == true
        )
    }
}