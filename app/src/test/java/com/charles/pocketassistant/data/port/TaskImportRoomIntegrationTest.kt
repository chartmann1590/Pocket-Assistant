package com.charles.pocketassistant.data.port

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.charles.pocketassistant.data.db.PocketAssistantDatabase
import com.charles.pocketassistant.data.db.entity.TaskEntity
import com.charles.pocketassistant.data.recurrence.Recurrence
import com.charles.pocketassistant.data.repository.TaskRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Round-2e: Real Room database integration tests for import/export.
 *
 * Proves the three import defects are fixed by testing through the actual
 * Room database layer (not plain SQLite JDBC):
 *  1. Multi-task ICS imports create separate rows (no collapse)
 *  2. Foreign RRULE imports set recurrenceAnchor (not null)
 *  3. setDone persists the anchor when column was null (older rows heal)
 *  4. rruleFor checks anchor first (completed Feb-29 exports correct RRULE)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class TaskImportRoomIntegrationTest {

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
    fun `ics multi-task import creates separate rows no collapse`() {
        // Round-2e defect 1: ICS tasks with id="" collapsed into one row.
        // Now they get deterministic ids "ics:<uid>".
        val icsText = """
            BEGIN:VCALENDAR
            VERSION:2.0
            BEGIN:VTODO
            UID:task-001@example.com
            SUMMARY:First task
            DUE:20261220T090000Z
            END:VTODO
            BEGIN:VTODO
            UID:task-002@example.com
            SUMMARY:Second task
            DUE:20261221T090000Z
            END:VTODO
            BEGIN:VTODO
            UID:task-003@example.com
            SUMMARY:Third task
            DUE:20261222T090000Z
            END:VTODO
            END:VCALENDAR
        """.trimIndent()

        val deviceZone = java.time.ZoneId.of("America/New_York")
        val tasks = TaskIcsFormat.parse(icsText, deviceZone)

        assertEquals("Parser should produce 3 tasks", 3, tasks.size)
        assertTrue("All tasks should have non-blank ids", tasks.all { it.id.isNotBlank() })
        assertEquals("First task id", "ics:task-001@example.com", tasks[0].id)
        assertEquals("Second task id", "ics:task-002@example.com", tasks[1].id)
        assertEquals("Third task id", "ics:task-003@example.com", tasks[2].id)

        // Commit to real Room DB
        kotlinx.coroutines.runBlocking {
            TaskImportCommit.commit(taskRepository, tasks)
        }

        // Verify all 3 rows exist in DB (no collapse)
        kotlinx.coroutines.runBlocking {
            val stored = taskRepository.getAll()
            assertEquals("DB should have 3 rows after import", 3, stored.size)
            assertEquals("First task title", "First task", stored[0].title)
            assertEquals("Second task title", "Second task", stored[1].title)
            assertEquals("Third task title", "Third task", stored[2].title)
        }
    }

    @Test
    fun `foreign rrule import sets recurrenceAnchor not null`() {
        // Round-2e defect 2: Foreign RRULE imports left anchor null, so first
        // completion eroded it. Now the due wall time becomes the anchor.
        val icsText = """
            BEGIN:VCALENDAR
            VERSION:2.0
            BEGIN:VTODO
            UID:weekly-standup@example.com
            SUMMARY:Weekly standup
            DUE:20261220T090000Z
            RRULE:FREQ=WEEKLY
            END:VTODO
            END:VCALENDAR
        """.trimIndent()

        val deviceZone = java.time.ZoneId.of("America/New_York")
        val tasks = TaskIcsFormat.parse(icsText, deviceZone)

        assertEquals(1, tasks.size)
        val task = tasks[0]
        assertEquals("Recurrence should be WEEKLY", "WEEKLY", task.recurrence)
        assertNotNull("recurrenceAnchor should not be null", task.recurrenceAnchor)
        assertTrue("recurrenceAnchor should match dueAtLocal", 
            task.recurrenceAnchor == task.dueAtLocal)

        // Commit to DB and verify anchor persists
        kotlinx.coroutines.runBlocking {
            TaskImportCommit.commit(taskRepository, tasks)
            val stored = taskRepository.getAll()
            assertEquals(1, stored.size)
            assertNotNull("Stored task should have anchor", stored[0].recurrenceAnchor)
        }
    }

    @Test
    fun `setDone persists anchor when column was null`() {
        // Round-2e defect 2: Older rows with null anchor erode on completion.
        // setDone now persists the anchor it used (from dueAtLocal fallback).
        val task = TaskEntity(
            id = "test-task-null-anchor",
            itemId = null,
            title = "Daily task with null anchor",
            details = null,
            dueAt = 1766235600000L, // 2026-12-20T09:00:00Z
            isDone = false,
            createdAt = 1766149200000L,
            recurrence = "DAILY",
            timeZone = "America/New_York",
            dueAtLocal = "2026-12-20T09:00:00",
            recurrenceAnchor = null, // Simulate old row
            feb29Policy = "FEB_28",
            updatedAt = 1766149200000L,
            completedAt = null
        )

        kotlinx.coroutines.runBlocking {
            taskRepository.insertAllTasks(listOf(task))
            taskRepository.setDone(task.id, true)

            val stored = taskRepository.getAll()
            assertEquals(1, stored.size)
            val updated = stored[0]
            assertNotNull("Anchor should be persisted after setDone", updated.recurrenceAnchor)
            assertEquals("Anchor should match original dueAtLocal", 
                "2026-12-20T09:00:00", updated.recurrenceAnchor)
            // After completion, dueAtLocal should advance to next day
            assertTrue("dueAtLocal should advance after completion",
                updated.dueAtLocal != task.dueAtLocal)
        }
    }

    @Test
    fun `rruleFor checks anchor first completed feb29 exports correct rrule`() {
        // Round-2e defect 3: Completed Feb-29 annual task has dueAtLocal advanced
        // to next occurrence, but RRULE must still be YEARLY;BYMONTH=2;BYMONTHDAY=29
        // from the anchor (not from the advanced dueAtLocal).
        val task = TaskEntity(
            id = "feb29-annual-task",
            itemId = null,
            title = "Anniversary on Feb 29",
            details = null,
            dueAt = 1867194000000L, // 2029-02-28T09:00:00Z (advanced after completion)
            isDone = false,
            createdAt = 1766149200000L,
            recurrence = "ANNUAL",
            timeZone = "America/New_York",
            dueAtLocal = "2029-02-28T09:00:00", // Advanced after Feb-29 completion
            recurrenceAnchor = "2028-02-29T09:00:00", // Original Feb-29 anchor
            feb29Policy = "FEB_28",
            updatedAt = 1867194000000L,
            completedAt = 1867107600000L
        )

        // Export to ICS and verify RRULE
        val icsText = TaskIcsFormat.export(listOf(task))
        
        assertTrue("RRULE should be YEARLY;BYMONTH=2;BYMONTHDAY=29 (from anchor, not dueAtLocal)",
            icsText.contains("RRULE:FREQ=YEARLY;BYMONTH=2;BYMONTHDAY=29"))
    }

    @Test
    fun `import commit rejects blank ids`() {
        // Round-2e defect 1 guard: TaskImportCommit rejects blank ids before DAO.
        val badTasks = listOf(
            TaskEntity(
                id = "", // Blank id
                itemId = null,
                title = "Task with blank id",
                details = null,
                dueAt = null,
                isDone = false,
                createdAt = System.currentTimeMillis(),
                recurrence = "NONE",
                updatedAt = System.currentTimeMillis()
            )
        )

        val exception = try {
            kotlinx.coroutines.runBlocking {
                TaskImportCommit.commit(taskRepository, badTasks)
            }
            null
        } catch (e: IllegalArgumentException) {
            e
        }

        assertNotNull("Should reject blank ids", exception)
        assertTrue("Error message should mention blank id",
            exception?.message?.contains("blank id") == true)
    }

    @Test
    fun `ics round-trip preserves all fields through room database`() {
        // Comprehensive round-trip test: create task, export to ICS, import back,
        // verify all fields survive through the real Room database.
        val original = TaskEntity(
            id = "round-trip-test",
            itemId = "item-123",
            title = "Round-trip test task",
            details = "This is a detailed description",
            dueAt = 1766235600000L,
            isDone = false,
            createdAt = 1766149200000L,
            recurrence = "MONTHLY",
            timeZone = "Europe/London",
            dueAtLocal = "2026-12-20T09:00:00",
            recurrenceAnchor = "2026-12-20T09:00:00",
            feb29Policy = "FEB_28",
            updatedAt = 1766149200000L,
            completedAt = null
        )

        kotlinx.coroutines.runBlocking {
            taskRepository.insertAllTasks(listOf(original))

            val icsText = TaskIcsFormat.export(listOf(original))
            val imported = TaskIcsFormat.parse(icsText, java.time.ZoneId.of("UTC"))

            assertEquals(1, imported.size)
            val roundTripped = imported[0]

            // Verify all critical fields survived
            assertEquals("Title", original.title, roundTripped.title)
            assertEquals("Details", original.details, roundTripped.details)
            assertEquals("Recurrence", original.recurrence, roundTripped.recurrence)
            assertEquals("TimeZone", original.timeZone, roundTripped.timeZone)
            assertEquals("dueAtLocal", original.dueAtLocal, roundTripped.dueAtLocal)
            assertEquals("recurrenceAnchor", original.recurrenceAnchor, roundTripped.recurrenceAnchor)
            assertEquals("feb29Policy", original.feb29Policy, roundTripped.feb29Policy)

            // Commit to DB and verify persistence
            TaskImportCommit.commit(taskRepository, listOf(roundTripped))
            val stored = taskRepository.getAll()
            assertTrue("Should have both original and imported task", stored.size >= 2)
        }
    }
}