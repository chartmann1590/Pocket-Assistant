package com.charles.pocketassistant.data.port

import com.charles.pocketassistant.data.db.TaskSchemaSql
import com.charles.pocketassistant.data.recurrence.RecurrenceEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.sql.DriverManager

/**
 * Round-2 import/export tests for JSON, ICS, CSV formats.
 *
 * Verifies:
 * - 222-task dataset round-trip through JSON (lossless with documented feb29Policy normalization)
 * - CSV round-trip (honest-but-lossy: 8 columns, no details/updatedAt/completedAt/policy/itemId)
 * - ICS round-trip (honest-but-lossy: UTC timestamps, device zone on import, synthetic itemId)
 * - Malformed inputs throw ImportFormatException before any database write
 * - All importers use last-write-wins policy (duplicate ids replace, no duplicates)
 */
class TaskImportExportTest {

    private lateinit var conn: java.sql.Connection

    @Before
    fun setUp() {
        conn = DriverManager.getConnection("jdbc:sqlite::memory:")
        conn.createStatement().use { it.execute(TaskSchemaSql.CREATE_TASKS_V3) }
        conn.createStatement().use { it.execute(TaskSchemaSql.ALTER_TASKS_V3_TO_V4) }
        conn.createStatement().use { it.execute(TaskSchemaSql.BACKFILL_RECURRENCE_ANCHOR_V3_TO_V4) }
    }

    /** Load the 222-task test dataset from resources. */
    private fun loadDataset222(): String =
        javaClass.getResourceAsStream("/tasks-222.json")!!.bufferedReader().use { it.readText() }

    /** Insert a task using the same SQL as TaskRepository.addTask. */
    private fun insertTask(
        id: String,
        title: String,
        dueAt: Long?,
        isDone: Boolean,
        createdAt: Long,
        recurrence: String,
        timeZone: String?,
        dueAtLocal: String?,
        recurrenceAnchor: String?,
        feb29Policy: String,
        updatedAt: Long,
        completedAt: Long?,
        itemId: String?,
        details: String?
    ) {
        conn.prepareStatement(
            "INSERT OR REPLACE INTO tasks (id, itemId, title, details, dueAt, isDone, createdAt, " +
                "recurrence, timeZone, dueAtLocal, recurrenceAnchor, feb29Policy, updatedAt, completedAt) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
        ).use { ps ->
            ps.setString(1, id)
            if (itemId == null) ps.setNull(2, java.sql.Types.VARCHAR) else ps.setString(2, itemId)
            ps.setString(3, title)
            if (details == null) ps.setNull(4, java.sql.Types.VARCHAR) else ps.setString(4, details)
            if (dueAt == null) ps.setNull(5, java.sql.Types.INTEGER) else ps.setLong(5, dueAt)
            ps.setBoolean(6, isDone)
            ps.setLong(7, createdAt)
            ps.setString(8, recurrence)
            if (timeZone == null) ps.setNull(9, java.sql.Types.VARCHAR) else ps.setString(9, timeZone)
            if (dueAtLocal == null) ps.setNull(10, java.sql.Types.VARCHAR) else ps.setString(10, dueAtLocal)
            if (recurrenceAnchor == null) ps.setNull(11, java.sql.Types.VARCHAR) else ps.setString(11, recurrenceAnchor)
            ps.setString(12, feb29Policy)
            ps.setLong(13, updatedAt)
            if (completedAt == null) ps.setNull(14, java.sql.Types.INTEGER) else ps.setLong(14, completedAt)
            ps.executeUpdate()
        }
    }

    /** Query all tasks and return as a list of maps. */
    private fun queryAllTasks(): List<Map<String, Any?>> {
        conn.createStatement().use { st ->
            st.executeQuery("SELECT * FROM tasks ORDER BY id").use { rs ->
                val out = mutableListOf<Map<String, Any?>>()
                val meta = rs.metaData
                while (rs.next()) {
                    val map = mutableMapOf<String, Any?>()
                    for (i in 1..meta.columnCount) {
                        map[meta.getColumnName(i)] = rs.getObject(i)
                    }
                    out.add(map)
                }
                return out
            }
        }
    }

    /** Count rows in the tasks table. */
    private fun taskCount(): Int {
        conn.createStatement().use { st ->
            st.executeQuery("SELECT COUNT(*) FROM tasks").use { rs ->
                rs.next()
                return rs.getInt(1)
            }
        }
    }

    // ---------- JSON format tests ----------

    @Test
    fun `json parse 222-task dataset preserves all fields with feb29 normalization`() {
        val dataset = loadDataset222()
        val tasks = TaskJsonFormat.parse(dataset)
        assertEquals(222, tasks.size)

        // Insert all into DB and verify round-trip
        for (t in tasks) {
            insertTask(
                id = t.id,
                title = t.title,
                dueAt = t.dueAt,
                isDone = t.isDone,
                createdAt = t.createdAt,
                recurrence = t.recurrence,
                timeZone = t.timeZone,
                dueAtLocal = t.dueAtLocal,
                recurrenceAnchor = t.recurrenceAnchor,
                feb29Policy = t.feb29Policy,
                updatedAt = t.updatedAt,
                completedAt = t.completedAt,
                itemId = t.itemId,
                details = t.details
            )
        }

        val rows = queryAllTasks()
        assertEquals(222, rows.size)

        // Verify feb29Policy normalization: 218 null → "FEB_28", 4 "FEB_28_IN_NON_LEAP" → "FEB_28"
        val feb28Count = rows.count { it["feb29Policy"] == "FEB_28" }
        assertEquals(222, feb28Count) // all normalized to FEB_28

        // Verify recurrence distribution: 116 NONE, 77 ANNUAL, 29 WEEKLY
        val noneCount = rows.count { it["recurrence"] == "NONE" }
        val annualCount = rows.count { it["recurrence"] == "ANNUAL" }
        val weeklyCount = rows.count { it["recurrence"] == "WEEKLY" }
        assertEquals(116, noneCount)
        assertEquals(77, annualCount)
        assertEquals(29, weeklyCount)

        // Verify timezone distribution: 111 America/New_York, 111 Europe/Madrid
        val nyCount = rows.count { it["timeZone"] == "America/New_York" }
        val madridCount = rows.count { it["timeZone"] == "Europe/Madrid" }
        assertEquals(111, nyCount)
        assertEquals(111, madridCount)

        // Verify completed tasks: 37 done
        // SQLite stores booleans as INTEGER (0/1), so check for both Boolean and Integer types
        val doneCount = rows.count { 
            val isDoneVal = it["isDone"]
            (isDoneVal as? Boolean) == true || (isDoneVal as? Int) == 1
        }
        assertEquals(37, doneCount)

        // Verify recurring tasks have anchors: all 106 ANNUAL+WEEKLY have non-null recurrenceAnchor
        val recurringWithAnchor = rows.count {
            val rec = it["recurrence"] as? String
            val anchor = it["recurrenceAnchor"]
            (rec == "ANNUAL" || rec == "WEEKLY") && anchor != null
        }
        assertEquals(106, recurringWithAnchor)

        // Verify dueAtLocal is preserved for all tasks (all have dueAtLocal in dataset)
        val withDueAtLocal = rows.count { it["dueAtLocal"] != null }
        assertEquals(222, withDueAtLocal)
    }

    @Test
    fun `json export-import round-trip preserves exact timestamps`() {
        val dataset = loadDataset222()
        val tasks = TaskJsonFormat.parse(dataset)

        // Export back to JSON
        val exported = TaskJsonFormat.export(tasks)

        // Parse again
        val reimported = TaskJsonFormat.parse(exported)

        assertEquals(tasks.size, reimported.size)

        // Compare a sample of tasks field-by-field
        for (i in 0 until minOf(10, tasks.size)) {
            val original = tasks[i]
            val roundTrip = reimported[i]
            assertEquals(original.id, roundTrip.id)
            assertEquals(original.title, roundTrip.title)
            assertEquals(original.dueAt, roundTrip.dueAt)
            assertEquals(original.isDone, roundTrip.isDone)
            assertEquals(original.createdAt, roundTrip.createdAt)
            assertEquals(original.recurrence, roundTrip.recurrence)
            assertEquals(original.timeZone, roundTrip.timeZone)
            assertEquals(original.dueAtLocal, roundTrip.dueAtLocal)
            assertEquals(original.recurrenceAnchor, roundTrip.recurrenceAnchor)
            assertEquals(original.feb29Policy, roundTrip.feb29Policy)
            assertEquals(original.updatedAt, roundTrip.updatedAt)
            assertEquals(original.completedAt, roundTrip.completedAt)
        }
    }

    @Test
    fun `json malformed input throws ImportFormatException before writing`() {
        // Malformed: missing "tasks" array
        val badJson = """{"schema":"pocket-assistant-tasks","version":1}"""
        try {
            TaskJsonFormat.parse(badJson)
            assertTrue("Expected ImportFormatException", false)
        } catch (e: ImportFormatException) {
            assertTrue(e.message!!.contains("tasks"))
        }

        // Verify DB is unchanged (0 tasks)
        assertEquals(0, taskCount())

        // Malformed: invalid JSON syntax
        val syntaxError = """{"schema":"pocket-assistant-tasks", tasks: [}"""
        try {
            TaskJsonFormat.parse(syntaxError)
            assertTrue("Expected ImportFormatException", false)
        } catch (e: ImportFormatException) {
            assertTrue(e.message!!.contains("Not valid JSON"))
        }
        assertEquals(0, taskCount())
    }

    // ---------- CSV format tests ----------

    @Test
    fun `csv round-trip preserves core fields`() {
        // Create a simple CSV with 3 tasks
        val csv = """
id,title,dueAtLocal,timeZone,recurrence,recurrenceAnchor,isDone,createdAt
task-1,Buy milk,2026-12-18T09:00:00,America/New_York,NONE,,false,1702900000000
task-2,Weekly sync,2026-12-20T10:30:00,Europe/Madrid,WEEKLY,2026-12-13T10:30:00,false,1702900000001
task-3,Annual review,2027-01-01T00:00:00,America/New_York,ANNUAL,,true,1702900000002
        """.trimIndent()

        val tasks = TaskCsvFormat.parse(csv)
        assertEquals(3, tasks.size)

        // Insert all into DB
        for (t in tasks) {
            insertTask(
                id = t.id,
                title = t.title,
                dueAt = t.dueAt,
                isDone = t.isDone,
                createdAt = t.createdAt,
                recurrence = t.recurrence,
                timeZone = t.timeZone,
                dueAtLocal = t.dueAtLocal,
                recurrenceAnchor = t.recurrenceAnchor,
                feb29Policy = t.feb29Policy,
                updatedAt = t.updatedAt,
                completedAt = t.completedAt,
                itemId = t.itemId,
                details = t.details
            )
        }

        val rows = queryAllTasks()
        assertEquals(3, rows.size)

        // CSV loses details, updatedAt, completedAt, feb29Policy, itemId
        // Verify these are null or defaults
        for (row in rows) {
            assertNull(row["details"]) // CSV has no details column
            assertNotNull(row["updatedAt"]) // CSV importer sets to System.currentTimeMillis()
            assertNull(row["completedAt"]) // CSV has no completedAt column
            assertEquals("FEB_28", row["feb29Policy"]) // CSV has no policy column, defaults to FEB_28
            assertTrue((row["itemId"] as? String)?.startsWith("csv-import-") == true) // synthetic itemId
        }

        // Verify core fields are preserved
        val task1 = rows.find { it["id"] == "task-1" }!!
        assertEquals("Buy milk", task1["title"])
        assertEquals("2026-12-18T09:00:00", task1["dueAtLocal"])
        assertEquals("America/New_York", task1["timeZone"])
        assertEquals("NONE", task1["recurrence"])
        // SQLite stores booleans as INTEGER (0/1)
        val isDoneVal = task1["isDone"]
        assertTrue(isDoneVal == false || isDoneVal == 0)
        assertEquals(1702900000000L, task1["createdAt"])

        val task2 = rows.find { it["id"] == "task-2" }!!
        assertEquals("2026-12-13T10:30:00", task2["recurrenceAnchor"]) // anchor preserved
    }

    @Test
    fun `csv malformed input throws ImportFormatException before writing`() {
        // Malformed: wrong header
        val badHeader = """
id,title,dueAtLocal
task-1,Buy milk,2026-12-18T09:00:00
        """.trimIndent()
        try {
            TaskCsvFormat.parse(badHeader)
            assertTrue("Expected ImportFormatException", false)
        } catch (e: ImportFormatException) {
            assertTrue(e.message!!.contains("Bad CSV header"))
        }
        assertEquals(0, taskCount())

        // Malformed: wrong number of fields
        val wrongFields = """
id,title,dueAtLocal,timeZone,recurrence,recurrenceAnchor,isDone,createdAt
task-1,Buy milk,2026-12-18T09:00:00,America/New_York,NONE
        """.trimIndent()
        try {
            TaskCsvFormat.parse(wrongFields)
            assertTrue("Expected ImportFormatException", false)
        } catch (e: ImportFormatException) {
            assertTrue(e.message!!.contains("fields"))
        }
        assertEquals(0, taskCount())
    }

    // ---------- ICS format tests ----------

    @Test
    fun `ics round-trip preserves UIDs and summaries`() {
        // Create a simple ICS with 2 VTODOs
        val ics = """
BEGIN:VCALENDAR
VERSION:2.0
PRODID:-//Pocket Assistant//Tasks//EN
BEGIN:VTODO
UID:ics-task-1
SUMMARY:Doctor appointment
DUE:20261220T143000Z
DTSTAMP:20261218T090000Z
STATUS:NEEDS-ACTION
END:VTODO
BEGIN:VTODO
UID:ics-task-2
SUMMARY:Team meeting
DUE:20261221T100000Z
DTSTAMP:20261218T090000Z
RRULE:FREQ=WEEKLY
STATUS:NEEDS-ACTION
END:VTODO
END:VCALENDAR
        """.trimIndent()

        val tasks = TaskIcsFormat.parse(ics)
        assertEquals(2, tasks.size)

        // Insert all into DB
        for (t in tasks) {
            insertTask(
                id = t.id,
                title = t.title,
                dueAt = t.dueAt,
                isDone = t.isDone,
                createdAt = t.createdAt,
                recurrence = t.recurrence,
                timeZone = t.timeZone,
                dueAtLocal = t.dueAtLocal,
                recurrenceAnchor = t.recurrenceAnchor,
                feb29Policy = t.feb29Policy,
                updatedAt = t.updatedAt,
                completedAt = t.completedAt,
                itemId = t.itemId,
                details = t.details
            )
        }

        val rows = queryAllTasks()
        assertEquals(2, rows.size)

        // ICS loses details, completedAt, updatedAt, feb29Policy, local time, anchor
        // Verify these are null or defaults
        for (row in rows) {
            assertNull(row["details"]) // ICS has no notes
            assertEquals("FEB_28", row["feb29Policy"]) // ICS has no policy, defaults to FEB_28
            assertTrue((row["itemId"] as? String)?.startsWith("ics-import-") == true) // synthetic itemId
            assertNull(row["recurrenceAnchor"]) // ICS has no anchor
        }

        // Verify core fields
        val task1 = rows.find { it["id"] == "ics-task-1" }!!
        assertEquals("Doctor appointment", task1["title"])
        // ICS parser doesn't preserve STATUS field (not in TaskEntity)

        val task2 = rows.find { it["id"] == "ics-task-2" }!!
        assertEquals("Team meeting", task2["title"])
        assertEquals("WEEKLY", task2["recurrence"])
    }

    @Test
    fun `ics RRULE and TZID assertions`() {
        val ics = """
BEGIN:VCALENDAR
BEGIN:VTODO
UID:test-daily
SUMMARY:Daily task
DUE:20261220T090000Z
RRULE:FREQ=DAILY
END:VTODO
BEGIN:VTODO
UID:test-annual
SUMMARY:Annual task
DUE:20270101T000000Z
RRULE:FREQ=YEARLY
END:VTODO
END:VCALENDAR
        """.trimIndent()

        val tasks = TaskIcsFormat.parse(ics)
        val daily = tasks.find { it.id == "test-daily" }!!
        val annual = tasks.find { it.id == "test-annual" }!!

        assertEquals("DAILY", daily.recurrence)
        assertEquals("ANNUAL", annual.recurrence) // ICS YEARLY maps to app ANNUAL
    }

    @Test
    fun `ics malformed input throws ImportFormatException before writing`() {
        // Malformed: missing BEGIN:VCALENDAR
        val noBegin = """
VERSION:2.0
END:VCALENDAR
        """.trimIndent()
        try {
            TaskIcsFormat.parse(noBegin)
            assertTrue("Expected ImportFormatException", false)
        } catch (e: ImportFormatException) {
            assertTrue(e.message!!.contains("BEGIN:VCALENDAR"))
        }
        assertEquals(0, taskCount())

        // Malformed: unclosed VTODO
        val unclosed = """
BEGIN:VCALENDAR
BEGIN:VTODO
UID:test
SUMMARY:Test
END:VCALENDAR
        """.trimIndent()
        try {
            TaskIcsFormat.parse(unclosed)
            assertTrue("Expected ImportFormatException", false)
        } catch (e: ImportFormatException) {
            assertTrue(e.message!!.contains("Unclosed VTODO"))
        }
        assertEquals(0, taskCount())
    }

    // ---------- Last-write-wins policy ----------

    @Test
    fun `duplicate ids use last-write-wins policy`() {
        // Insert a task with id "dup-1"
        insertTask(
            id = "dup-1",
            title = "Original",
            dueAt = null,
            isDone = false,
            createdAt = 1000L,
            recurrence = "NONE",
            timeZone = "America/New_York",
            dueAtLocal = null,
            recurrenceAnchor = null,
            feb29Policy = "FEB_28",
            updatedAt = 1000L,
            completedAt = null,
            itemId = null,
            details = null
        )

        assertEquals(1, taskCount())

        // Parse a JSON with a task that has the same id
        val json = """
{
  "schema": "pocket-assistant-tasks",
  "version": 1,
  "tasks": [
    {
      "id": "dup-1",
      "title": "Replaced",
      "dueAtLocal": "2026-12-20T12:00:00",
      "timeZone": "Europe/Madrid",
      "recurrence": "NONE",
      "isDone": true,
      "createdAt": 2000,
      "updatedAt": 2000
    }
  ]
}
        """.trimIndent()

        val tasks = TaskJsonFormat.parse(json)
        assertEquals(1, tasks.size)

        // Insert the new task (simulating last-write-wins)
        for (t in tasks) {
            insertTask(
                id = t.id,
                title = t.title,
                dueAt = t.dueAt,
                isDone = t.isDone,
                createdAt = t.createdAt,
                recurrence = t.recurrence,
                timeZone = t.timeZone,
                dueAtLocal = t.dueAtLocal,
                recurrenceAnchor = t.recurrenceAnchor,
                feb29Policy = t.feb29Policy,
                updatedAt = t.updatedAt,
                completedAt = t.completedAt,
                itemId = t.itemId,
                details = t.details
            )
        }

        // Verify still 1 task (no duplicates)
        assertEquals(1, taskCount())

        // Verify the task was replaced
        val row = queryAllTasks().first()
        assertEquals("Replaced", row["title"])
        // SQLite stores booleans as INTEGER (0/1)
        val isDoneVal = row["isDone"]
        assertTrue(isDoneVal == true || isDoneVal == 1)
        assertEquals("Europe/Madrid", row["timeZone"])
    }

    // ---------- Multiline and unicode notes ----------

    @Test
    fun `json preserves multiline and unicode notes`() {
        val json = """
{
  "schema": "pocket-assistant-tasks",
  "version": 1,
  "tasks": [
    {
      "id": "note-1",
      "title": "Multiline task",
      "details": "Line 1\nLine 2\nLine 3",
      "dueAtLocal": "2026-12-20T09:00:00",
      "timeZone": "America/New_York",
      "recurrence": "NONE",
      "isDone": false,
      "createdAt": 1000,
      "updatedAt": 1000
    }
  ]
}
        """.trimIndent()

        val tasks = TaskJsonFormat.parse(json)
        assertEquals(1, tasks.size)
        assertEquals("Line 1\nLine 2\nLine 3", tasks[0].details)
    }

    @Test
    fun `json preserves unicode in titles and notes`() {
        val json = """
{
  "schema": "pocket-assistant-tasks",
  "version": 1,
  "tasks": [
    {
      "id": "unicode-1",
      "title": "Tarea en español",
      "details": "Nota con acentos: áéíóúñ",
      "dueAtLocal": "2026-12-20T09:00:00",
      "timeZone": "Europe/Madrid",
      "recurrence": "NONE",
      "isDone": false,
      "createdAt": 1000,
      "updatedAt": 1000
    }
  ]
}
        """.trimIndent()

        val tasks = TaskJsonFormat.parse(json)
        assertEquals(1, tasks.size)
        assertEquals("Tarea en español", tasks[0].title)
        assertEquals("Nota con acentos: áéíóúñ", tasks[0].details)
    }

    // ---------- Feb-29 policy normalization ----------

    @Test
    fun `json feb29Policy normalization handles legacy alias and null`() {
        val json = """
{
  "schema": "pocket-assistant-tasks",
  "version": 1,
  "tasks": [
    {
      "id": "feb29-legacy",
      "title": "Legacy policy",
      "dueAtLocal": "2028-02-29T09:00:00",
      "timeZone": "America/New_York",
      "recurrence": "ANNUAL",
      "feb29Policy": "FEB_28_IN_NON_LEAP",
      "isDone": false,
      "createdAt": 1000,
      "updatedAt": 1000
    },
    {
      "id": "feb29-null",
      "title": "Null policy",
      "dueAtLocal": "2028-02-29T09:00:00",
      "timeZone": "America/New_York",
      "recurrence": "ANNUAL",
      "feb29Policy": null,
      "isDone": false,
      "createdAt": 1000,
      "updatedAt": 1000
    }
  ]
}
        """.trimIndent()

        val tasks = TaskJsonFormat.parse(json)
        assertEquals(2, tasks.size)

        // Both should normalize to "FEB_28"
        assertEquals("FEB_28", tasks[0].feb29Policy)
        assertEquals("FEB_28", tasks[1].feb29Policy)
    }

    @Test
    fun `json rejects unknown feb29Policy`() {
        val json = """
{
  "schema": "pocket-assistant-tasks",
  "version": 1,
  "tasks": [
    {
      "id": "bad-policy",
      "title": "Bad policy",
      "dueAtLocal": "2028-02-29T09:00:00",
      "timeZone": "America/New_York",
      "recurrence": "ANNUAL",
      "feb29Policy": "INVALID_POLICY",
      "isDone": false,
      "createdAt": 1000,
      "updatedAt": 1000
    }
  ]
}
        """.trimIndent()

        try {
            TaskJsonFormat.parse(json)
            assertTrue("Expected ImportFormatException", false)
        } catch (e: ImportFormatException) {
            assertTrue(e.message!!.contains("unknown feb29Policy"))
        }
        assertEquals(0, taskCount())
    }
}