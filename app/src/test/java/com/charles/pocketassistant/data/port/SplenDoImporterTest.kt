package com.charles.pocketassistant.data.port

import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.charles.pocketassistant.data.recurrence.Recurrence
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
import java.io.File

/**
 * Round-17: tests for the SplenDO `.tasksbak` importer.
 *
 * Runs under Robolectric so the real Android `SQLiteDatabase` read path is
 * exercised: synthetic `.tasksbak` files are built on disk with the framework
 * SQLite, then read back through [SplenDoImporter.importTasks].
 *
 * Pins:
 *  - recurrence mapping (tRepeatMode -> Recurrence), incl. custom mode 6
 *  - date-only handling (tHasDueHour=0 -> 09:00 local wall time)
 *  - defensive list resolution (missing/blank list table -> null, no throw)
 *  - read-only behavior (source file untouched)
 *  - malformed/non-SQLite input -> ImportFormatException
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SplenDoImporterTest {

    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = File(ApplicationProvider.getApplicationContext<android.app.Application>().cacheDir, "splendo-test-${System.nanoTime()}")
        dir.mkdirs()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    /** Build a synthetic .tasksbak file on disk with the given SQL. */
    private fun buildTasksBak(name: String, body: (SQLiteDatabase) -> Unit): File {
        val f = File(dir, name)
        val db = SQLiteDatabase.openOrCreateDatabase(f, null)
        try {
            body(db)
        } finally {
            db.close()
        }
        return f
    }

    private fun exec(db: SQLiteDatabase, sql: String) = db.execSQL(sql)

    // ---------- recurrence mapping ----------

    @Test
    fun `mapRepeatMode maps fixed modes`() {
        assertEquals(Recurrence.NONE, SplenDoImporter.mapRepeatMode(0, null))
        assertEquals(Recurrence.DAILY, SplenDoImporter.mapRepeatMode(1, null))
        assertEquals(Recurrence.WEEKLY, SplenDoImporter.mapRepeatMode(2, null))
        assertEquals(Recurrence.MONTHLY, SplenDoImporter.mapRepeatMode(3, null))
        assertEquals(Recurrence.MONTHLY, SplenDoImporter.mapRepeatMode(4, null))
        assertEquals(Recurrence.ANNUAL, SplenDoImporter.mapRepeatMode(5, null))
    }

    @Test
    fun `mapRepeatMode derives custom mode 6 from period`() {
        assertEquals(Recurrence.DAILY, SplenDoImporter.mapRepeatMode(6, 1))
        assertEquals(Recurrence.DAILY, SplenDoImporter.mapRepeatMode(6, 0))
        assertEquals(Recurrence.DAILY, SplenDoImporter.mapRepeatMode(6, null))
        assertEquals(Recurrence.WEEKLY, SplenDoImporter.mapRepeatMode(6, 7))
        assertEquals(Recurrence.WEEKLY, SplenDoImporter.mapRepeatMode(6, 14))
        assertEquals(Recurrence.MONTHLY, SplenDoImporter.mapRepeatMode(6, 10))
        assertEquals(Recurrence.ANNUAL, SplenDoImporter.mapRepeatMode(6, 365))
        assertEquals(Recurrence.ANNUAL, SplenDoImporter.mapRepeatMode(6, 400))
    }

    @Test
    fun `mapRepeatMode unknown mode falls back to NONE`() {
        assertEquals(Recurrence.NONE, SplenDoImporter.mapRepeatMode(99, null))
        assertEquals(Recurrence.NONE, SplenDoImporter.mapRepeatMode(null, null))
        assertEquals(Recurrence.NONE, SplenDoImporter.mapRepeatMode(-1, null))
    }

    // ---------- date-only handling ----------

    @Test
    fun `mapDueMillis date-only pins to 0900 local`() {
        val zone = java.time.ZoneId.of("America/New_York")
        // 2026-12-26 00:30 UTC -> in NY that is 2026-12-25 19:30 local.
        // Date-only stamp: local date 2026-12-25, pinned to 09:00 NY = 14:00 UTC.
        val stamp = java.time.LocalDateTime.of(2026, 12, 25, 19, 30)
            .atZone(zone).toInstant().toEpochMilli()
        val result = SplenDoImporter.mapDueMillis(stamp, hasDueHour = false, zone = zone)
        val expected = java.time.LocalDate.of(2026, 12, 25).atTime(9, 0)
            .atZone(zone).toInstant().toEpochMilli()
        assertEquals(expected, result)
    }

    @Test
    fun `mapDueMillis with hour keeps stamp`() {
        val zone = java.time.ZoneId.of("America/New_York")
        val stamp = 1_700_000_000_000L
        assertEquals(stamp, SplenDoImporter.mapDueMillis(stamp, hasDueHour = true, zone = zone))
    }

    @Test
    fun `mapDueMillis null or non-positive is null`() {
        val zone = java.time.ZoneId.systemDefault()
        assertNull(SplenDoImporter.mapDueMillis(null, true, zone))
        assertNull(SplenDoImporter.mapDueMillis(0L, false, zone))
        assertNull(SplenDoImporter.mapDueMillis(-5L, true, zone))
    }

    // ---------- list resolution ----------

    @Test
    fun `resolveListName defensive`() {
        assertNull(SplenDoImporter.resolveListName(null, null))
        assertNull(SplenDoImporter.resolveListName(0L, null))
        assertNull(SplenDoImporter.resolveListName(-3L, mapOf(1L to "Work")))
        assertNull(SplenDoImporter.resolveListName(1L, null))
        assertNull(SplenDoImporter.resolveListName(1L, emptyMap()))
        assertNull(SplenDoImporter.resolveListName(9L, mapOf(1L to "Work")))
        assertNull(SplenDoImporter.resolveListName(1L, mapOf(1L to "   ")))
        assertEquals("Work", SplenDoImporter.resolveListName(1L, mapOf(1L to "Work")))
        assertEquals("Work", SplenDoImporter.resolveListName(1L, mapOf(1L to "  Work  ")))
    }

    // ---------- full import through Android SQLite ----------

    @Test
    fun `importTasks reads synthetic tasksbak with lists`() {
        val f = buildTasksBak("with-lists.tasksbak") { db ->
            exec(db, "CREATE TABLE Tasks (tID INTEGER PRIMARY KEY, tName TEXT NOT NULL, tDue INTEGER, tHasDueHour INTEGER DEFAULT 0, tDone INTEGER DEFAULT 0, tTaskListID INTEGER, tRepeatMode INTEGER DEFAULT 0, tRepeatMultiplier INTEGER DEFAULT 1, tRepeatPeriod INTEGER)")
            exec(db, "CREATE TABLE TaskLists (lID INTEGER PRIMARY KEY, lName TEXT NOT NULL)")
            exec(db, "INSERT INTO TaskLists (lID, lName) VALUES (1, 'Work'), (2, 'Personal')")
            exec(db, "INSERT INTO Tasks (tID, tName, tDue, tHasDueHour, tDone, tTaskListID, tRepeatMode, tRepeatMultiplier, tRepeatPeriod) VALUES (1, 'Weekly sync', 1702900000000, 1, 0, 1, 2, 1, 0)")
            exec(db, "INSERT INTO Tasks (tID, tName, tDue, tHasDueHour, tDone, tTaskListID, tRepeatMode, tRepeatMultiplier, tRepeatPeriod) VALUES (2, 'Annual review', 1702900000000, 0, 0, 2, 5, 1, 0)")
            exec(db, "INSERT INTO Tasks (tID, tName, tDue, tHasDueHour, tDone, tTaskListID, tRepeatMode, tRepeatMultiplier, tRepeatPeriod) VALUES (3, 'No date task', NULL, 0, 0, NULL, 0, 1, 0)")
        }

        val zone = java.time.ZoneId.of("America/New_York")
        val tasks = SplenDoImporter.importTasks(f, zone, nowMillis = 1_700_000_000_000L)

        assertEquals(3, tasks.size)
        val byId = tasks.associateBy { it.id }

        // Weekly sync: hour kept, WEEKLY, list Work
        val weekly = byId["splendo:1"]
        assertNotNull(weekly)
        assertEquals("Weekly sync", weekly!!.title)
        assertEquals(1702900000000L, weekly.dueAt)
        assertEquals(Recurrence.WEEKLY.name, weekly.recurrence)
        assertEquals("Work", weekly.listName)
        assertEquals(zone.id, weekly.timeZone)
        // Recurring -> anchor = first due
        assertNotNull(weekly.recurrenceAnchor)
        assertEquals(weekly.dueAtLocal, weekly.recurrenceAnchor)

        // Annual review: date-only -> 09:00 local, ANNUAL, list Personal
        val annual = byId["splendo:2"]
        assertNotNull(annual)
        assertEquals("Annual review", annual!!.title)
        assertEquals(Recurrence.ANNUAL.name, annual.recurrence)
        assertEquals("Personal", annual.listName)
        val expectedAnnualDue = java.time.Instant.ofEpochMilli(1702900000000L)
            .atZone(zone).toLocalDate().atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
        assertEquals(expectedAnnualDue, annual.dueAt)
        assertEquals("09:00:00", annual.dueAtLocal?.substringAfter('T'))

        // No date task: undated, NONE, no list
        val undated = byId["splendo:3"]
        assertNotNull(undated)
        assertNull(undated!!.dueAt)
        assertNull(undated.dueAtLocal)
        assertNull(undated.recurrenceAnchor)
        assertEquals(Recurrence.NONE.name, undated.recurrence)
        assertNull(undated.listName)
    }

    @Test
    fun `importTasks maps done state and completedAt`() {
        val f = buildTasksBak("done.tasksbak") { db ->
            exec(db, "CREATE TABLE Tasks (tID INTEGER PRIMARY KEY, tName TEXT NOT NULL, tDue INTEGER, tHasDueHour INTEGER DEFAULT 0, tDone INTEGER DEFAULT 0, tTaskListID INTEGER, tRepeatMode INTEGER DEFAULT 0, tRepeatMultiplier INTEGER DEFAULT 1, tRepeatPeriod INTEGER)")
            exec(db, "INSERT INTO Tasks (tID, tName, tDue, tHasDueHour, tDone, tTaskListID, tRepeatMode, tRepeatMultiplier, tRepeatPeriod) VALUES (7, 'Finished thing', 1702900000000, 1, 1, NULL, 0, 1, 0)")
        }
        val tasks = SplenDoImporter.importTasks(f, java.time.ZoneId.of("America/New_York"), nowMillis = 555L)
        assertEquals(1, tasks.size)
        assertTrue(tasks[0].isDone)
        assertEquals(555L, tasks[0].completedAt)
    }

    @Test
    fun `importTasks skips blank titles`() {
        val f = buildTasksBak("blank.tasksbak") { db ->
            exec(db, "CREATE TABLE Tasks (tID INTEGER PRIMARY KEY, tName TEXT NOT NULL, tDue INTEGER, tHasDueHour INTEGER DEFAULT 0, tDone INTEGER DEFAULT 0, tTaskListID INTEGER, tRepeatMode INTEGER DEFAULT 0, tRepeatMultiplier INTEGER DEFAULT 1, tRepeatPeriod INTEGER)")
            exec(db, "INSERT INTO Tasks (tID, tName, tDue, tHasDueHour, tDone, tTaskListID, tRepeatMode, tRepeatMultiplier, tRepeatPeriod) VALUES (1, '   ', NULL, 0, 0, NULL, 0, 1, 0)")
            exec(db, "INSERT INTO Tasks (tID, tName, tDue, tHasDueHour, tDone, tTaskListID, tRepeatMode, tRepeatMultiplier, tRepeatPeriod) VALUES (2, 'Real task', NULL, 0, 0, NULL, 0, 1, 0)")
        }
        val tasks = SplenDoImporter.importTasks(f)
        assertEquals(1, tasks.size)
        assertEquals("Real task", tasks[0].title)
    }

    @Test
    fun `importTasks without list table still imports uncategorized`() {
        val f = buildTasksBak("no-lists.tasksbak") { db ->
            exec(db, "CREATE TABLE Tasks (tID INTEGER PRIMARY KEY, tName TEXT NOT NULL, tDue INTEGER, tHasDueHour INTEGER DEFAULT 0, tDone INTEGER DEFAULT 0, tTaskListID INTEGER, tRepeatMode INTEGER DEFAULT 0, tRepeatMultiplier INTEGER DEFAULT 1, tRepeatPeriod INTEGER)")
            exec(db, "INSERT INTO Tasks (tID, tName, tDue, tHasDueHour, tDone, tTaskListID, tRepeatMode, tRepeatMultiplier, tRepeatPeriod) VALUES (1, 'Orphan', NULL, 0, 0, 4, 0, 1, 0)")
        }
        val tasks = SplenDoImporter.importTasks(f)
        assertEquals(1, tasks.size)
        assertNull("List id 4 with no list table must resolve to null", tasks[0].listName)
    }

    @Test
    fun `importTasks blank list name resolves to null`() {
        val f = buildTasksBak("blank-list.tasksbak") { db ->
            exec(db, "CREATE TABLE Tasks (tID INTEGER PRIMARY KEY, tName TEXT NOT NULL, tDue INTEGER, tHasDueHour INTEGER DEFAULT 0, tDone INTEGER DEFAULT 0, tTaskListID INTEGER, tRepeatMode INTEGER DEFAULT 0, tRepeatMultiplier INTEGER DEFAULT 1, tRepeatPeriod INTEGER)")
            exec(db, "CREATE TABLE TaskLists (lID INTEGER PRIMARY KEY, lName TEXT NOT NULL)")
            exec(db, "INSERT INTO TaskLists (lID, lName) VALUES (1, '   ')")
            exec(db, "INSERT INTO Tasks (tID, tName, tDue, tHasDueHour, tDone, tTaskListID, tRepeatMode, tRepeatMultiplier, tRepeatPeriod) VALUES (1, 'Task', NULL, 0, 0, 1, 0, 1, 0)")
        }
        val tasks = SplenDoImporter.importTasks(f)
        assertEquals(1, tasks.size)
        assertNull(tasks[0].listName)
    }

    @Test
    fun `importTasks does not modify source file`() {
        val f = buildTasksBak("readonly.tasksbak") { db ->
            exec(db, "CREATE TABLE Tasks (tID INTEGER PRIMARY KEY, tName TEXT NOT NULL, tDue INTEGER, tHasDueHour INTEGER DEFAULT 0, tDone INTEGER DEFAULT 0, tTaskListID INTEGER, tRepeatMode INTEGER DEFAULT 0, tRepeatMultiplier INTEGER DEFAULT 1, tRepeatPeriod INTEGER)")
            exec(db, "INSERT INTO Tasks (tID, tName, tDue, tHasDueHour, tDone, tTaskListID, tRepeatMode, tRepeatMultiplier, tRepeatPeriod) VALUES (1, 'Keep me', NULL, 0, 0, NULL, 0, 1, 0)")
        }
        val before = f.readBytes()
        val tasks = SplenDoImporter.importTasks(f)
        assertEquals(1, tasks.size)
        val after = f.readBytes()
        assertTrue("Source file must not be modified", before.contentEquals(after))
    }

    @Test
    fun `importTasks rejects non-sqlite file`() {
        val f = File(dir, "notdb.tasksbak")
        f.writeText("this is not a database")
        try {
            SplenDoImporter.importTasks(f)
            throw AssertionError("Expected ImportFormatException")
        } catch (e: ImportFormatException) {
            assertTrue(e.message!!.contains("SQLite", ignoreCase = true) || e.message!!.contains("readable", ignoreCase = true))
        }
    }

    @Test
    fun `importTasks rejects sqlite without Tasks table`() {
        val f = buildTasksBak("no-tasks.tasksbak") { db ->
            exec(db, "CREATE TABLE Other (x INTEGER)")
        }
        try {
            SplenDoImporter.importTasks(f)
            throw AssertionError("Expected ImportFormatException")
        } catch (e: ImportFormatException) {
            assertTrue(e.message!!.contains("Tasks", ignoreCase = true))
        }
    }

    @Test
    fun `importTasks rejects missing file`() {
        try {
            SplenDoImporter.importTasks(File(dir, "missing.tasksbak"))
            throw AssertionError("Expected ImportFormatException")
        } catch (e: ImportFormatException) {
            assertTrue(e.message!!.contains("not found", ignoreCase = true))
        }
    }

    @Test
    fun `importTasks handles custom repeat mode 6`() {
        val f = buildTasksBak("custom.tasksbak") { db ->
            exec(db, "CREATE TABLE Tasks (tID INTEGER PRIMARY KEY, tName TEXT NOT NULL, tDue INTEGER, tHasDueHour INTEGER DEFAULT 0, tDone INTEGER DEFAULT 0, tTaskListID INTEGER, tRepeatMode INTEGER DEFAULT 0, tRepeatMultiplier INTEGER DEFAULT 1, tRepeatPeriod INTEGER)")
            // Every 10 days -> MONTHLY (no fixed-cadence match)
            exec(db, "INSERT INTO Tasks (tID, tName, tDue, tHasDueHour, tDone, tTaskListID, tRepeatMode, tRepeatMultiplier, tRepeatPeriod) VALUES (1, 'Every 10 days', 1702900000000, 1, 0, NULL, 6, 1, 10)")
            // Every 7 days -> WEEKLY
            exec(db, "INSERT INTO Tasks (tID, tName, tDue, tHasDueHour, tDone, tTaskListID, tRepeatMode, tRepeatMultiplier, tRepeatPeriod) VALUES (2, 'Every week', 1702900000000, 1, 0, NULL, 6, 1, 7)")
        }
        val tasks = SplenDoImporter.importTasks(f)
        assertEquals(2, tasks.size)
        val byId = tasks.associateBy { it.id }
        assertEquals(Recurrence.MONTHLY.name, byId["splendo:1"]!!.recurrence)
        assertEquals(Recurrence.WEEKLY.name, byId["splendo:2"]!!.recurrence)
    }
}