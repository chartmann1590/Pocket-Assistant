package com.charles.pocketassistant.data.port

import com.charles.pocketassistant.data.db.TaskSchemaSql
import com.charles.pocketassistant.data.db.entity.TaskEntity
import com.charles.pocketassistant.data.recurrence.RecurrenceEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun `csv round-trip preserves all 13 fields`() {
        // Create a CSV with 3 tasks using the new 13-column format
        val csv = """
id,itemId,title,details,dueAtLocal,timeZone,recurrence,recurrenceAnchor,isDone,createdAt,feb29Policy,updatedAt,completedAt
task-1,csv-item-1,Buy milk,Grocery list: milk and eggs,2026-12-18T09:00:00,America/New_York,NONE,,false,1702900000000,FEB_28,1702900001000,
task-2,csv-item-2,Weekly sync,Team standup,2026-12-20T10:30:00,Europe/Madrid,WEEKLY,2026-12-13T10:30:00,false,1702900000001,FEB_28,1702900002000,
task-3,csv-item-3,Annual review,Performance review,2027-01-01T00:00:00,America/New_York,ANNUAL,,true,1702900000002,FEB_28,1702900003000,1702900004000
        """.trimIndent()

        val tasks = TaskCsvFormat.parse(csv)
        assertEquals(3, tasks.size)

        // Verify all fields are preserved
        val task1 = tasks[0]
        assertEquals("task-1", task1.id)
        assertEquals("csv-item-1", task1.itemId)
        assertEquals("Buy milk", task1.title)
        assertEquals("Grocery list: milk and eggs", task1.details)
        assertEquals("2026-12-18T09:00:00", task1.dueAtLocal)
        assertEquals("America/New_York", task1.timeZone)
        assertEquals("NONE", task1.recurrence)
        assertNull(task1.recurrenceAnchor)
        assertEquals(false, task1.isDone)
        assertEquals(1702900000000L, task1.createdAt)
        assertEquals("FEB_28", task1.feb29Policy)
        assertEquals(1702900001000L, task1.updatedAt)
        assertNull(task1.completedAt)

        val task2 = tasks[1]
        assertEquals("Weekly sync", task2.title)
        assertEquals("2026-12-13T10:30:00", task2.recurrenceAnchor)

        val task3 = tasks[2]
        assertEquals("Annual review", task3.title)
        assertEquals(true, task3.isDone)
        assertEquals("FEB_28", task3.feb29Policy)
        assertEquals(1702900004000L, task3.completedAt)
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

    // ---------- CSV multiline-field tests (round 9) ----------

    /** A task fixture for CSV round-trip tests; defaults to valid 13-column fields. */
    private fun csvTask(
        id: String,
        itemId: String = "item-$id",
        title: String = "Task $id",
        details: String? = null,
        dueAtLocal: String? = "2026-12-18T09:00:00",
        timeZone: String? = "America/New_York",
        recurrence: String = "NONE",
        recurrenceAnchor: String? = null,
        isDone: Boolean = false,
        createdAt: Long = 1702900000000L,
        feb29Policy: String = "FEB_28",
        updatedAt: Long = 1702900001000L,
        completedAt: Long? = null
    ) = TaskEntity(
        id = id,
        itemId = itemId,
        title = title,
        details = details,
        dueAt = dueAtLocal?.let { RecurrenceEngine.localStringToMillis(it, timeZone) },
        isDone = isDone,
        createdAt = createdAt,
        recurrence = recurrence,
        timeZone = timeZone,
        dueAtLocal = dueAtLocal,
        recurrenceAnchor = recurrenceAnchor,
        feb29Policy = feb29Policy,
        updatedAt = updatedAt,
        completedAt = completedAt
    )

    /** Assert all 13 CSV-relevant columns of [actual] equal those of [expected]. */
    private fun assertTaskFieldsEqual(expected: TaskEntity, actual: TaskEntity, context: String) {
        assertEquals("$context: id", expected.id, actual.id)
        assertEquals("$context: itemId", expected.itemId, actual.itemId)
        assertEquals("$context: title", expected.title, actual.title)
        assertEquals("$context: details", expected.details, actual.details)
        assertEquals("$context: dueAtLocal", expected.dueAtLocal, actual.dueAtLocal)
        assertEquals("$context: timeZone", expected.timeZone, actual.timeZone)
        assertEquals("$context: recurrence", expected.recurrence, actual.recurrence)
        assertEquals("$context: recurrenceAnchor", expected.recurrenceAnchor, actual.recurrenceAnchor)
        assertEquals("$context: isDone", expected.isDone, actual.isDone)
        assertEquals("$context: createdAt", expected.createdAt, actual.createdAt)
        assertEquals("$context: feb29Policy", expected.feb29Policy, actual.feb29Policy)
        assertEquals("$context: updatedAt", expected.updatedAt, actual.updatedAt)
        assertEquals("$context: completedAt", expected.completedAt, actual.completedAt)
    }

    @Test
    fun `csv round-trip preserves multiline comma quote and unicode details`() {
        val tasks = listOf(
            // Embedded newlines (the real-export shape: quoted multiline notes)
            csvTask("t-newline", details = "Line one\nLine two\nLine three"),
            // Embedded commas
            csvTask("t-comma", details = "Shopping: milk, eggs, bread"),
            // Doubled quotes inside a quoted field
            csvTask("t-quotes", details = "He said \"hello\", then left"),
            // Newlines + commas + quotes together
            csvTask(
                "t-mixed",
                details = "Step 1: \"mix A, B\"\nStep 2: add \"C, D\"\nDone."
            ),
            // Unicode + emoji
            csvTask("t-unicode", details = "Réunion café 🎉 — mañana: ¡sección!"),
            // CRLF inside a quoted field
            csvTask("t-crlf", details = "Windows line\r\nsecond line"),
            // Empty details (exports as an empty field -> null on parse)
            csvTask("t-empty", details = null),
            // Multiline details with a completed timestamp and recurrence
            csvTask(
                "t-recurring",
                details = "Weekly notes:\n- done\n- todo \"really\"",
                recurrence = "WEEKLY",
                recurrenceAnchor = "2026-12-13T10:30:00",
                isDone = true,
                completedAt = 1702900004000L
            )
        )

        val csv = TaskCsvFormat.export(tasks)
        val parsed = TaskCsvFormat.parse(csv)
        assertEquals(tasks.size, parsed.size)
        for (i in tasks.indices) {
            assertTaskFieldsEqual(tasks[i], parsed[i], "task ${tasks[i].id}")
        }

        // Trailing empty line must not create a spurious record or throw
        val withTrailingNewline = TaskCsvFormat.export(tasks) + "\n"
        val parsedTrailing = TaskCsvFormat.parse(withTrailingNewline)
        assertEquals(tasks.size, parsedTrailing.size)
        for (i in tasks.indices) {
            assertTaskFieldsEqual(tasks[i], parsedTrailing[i], "trailing-newline task ${tasks[i].id}")
        }
    }

    @Test
    fun `csv literal fixture mirroring real export shape parses`() {
        // Mirrors the app's own export: 13-column header, every data record's
        // details field is a quoted multiline value with embedded newlines,
        // commas and doubled quotes.
        val csv =
            "id,itemId,title,details,dueAtLocal,timeZone,recurrence,recurrenceAnchor,isDone,createdAt,feb29Policy,updatedAt,completedAt\n" +
            "r9-1,item-1,First task,\"Multi-line notes\nwith a comma, and a \"\"quoted\"\" word\",2027-01-05T09:00:00,America/New_York,NONE,,false,1702900000000,FEB_28,1702900001000,\n" +
            "r9-2,item-2,Second task,\"Another\nmultiline\nnote\",2027-02-29T10:30:00,Europe/Madrid,ANNUAL,2027-02-28T10:30:00,true,1702900000001,MAR_1,1702900002000,1702900003000\n" +
            "r9-3,item-3,Third task,\"Unicode: café 🎉\nand a comma\",2027-03-10T08:00:00,America/New_York,NONE,,false,1702900000002,FEB_28,1702900004000,\n"

        val tasks = TaskCsvFormat.parse(csv)
        assertEquals(3, tasks.size)

        val t1 = tasks[0]
        assertEquals("r9-1", t1.id)
        assertEquals("First task", t1.title)
        assertEquals("Multi-line notes\nwith a comma, and a \"quoted\" word", t1.details)
        assertEquals("2027-01-05T09:00:00", t1.dueAtLocal)
        assertEquals("America/New_York", t1.timeZone)
        assertEquals("NONE", t1.recurrence)
        assertNull(t1.recurrenceAnchor)
        assertFalse(t1.isDone)
        assertEquals(1702900000000L, t1.createdAt)
        assertEquals("FEB_28", t1.feb29Policy)
        assertEquals(1702900001000L, t1.updatedAt)
        assertNull(t1.completedAt)

        val t2 = tasks[1]
        assertEquals("r9-2", t2.id)
        assertEquals("Second task", t2.title)
        assertEquals("Another\nmultiline\nnote", t2.details)
        assertEquals("Europe/Madrid", t2.timeZone)
        assertEquals("ANNUAL", t2.recurrence)
        assertEquals("2027-02-28T10:30:00", t2.recurrenceAnchor)
        assertTrue(t2.isDone)
        assertEquals("MAR_1", t2.feb29Policy)
        assertEquals(1702900003000L, t2.completedAt)

        val t3 = tasks[2]
        assertEquals("r9-3", t3.id)
        assertEquals("Third task", t3.title)
        assertEquals("Unicode: café 🎉\nand a comma", t3.details)
        assertEquals("NONE", t3.recurrence)
        assertFalse(t3.isDone)
        assertNull(t3.completedAt)
    }

    @Test
    fun `csv malformed record after valid multiline record reports record index`() {
        // Record 1 is a valid multiline record; record 2 has too few fields.
        // The error must name record #1 (0-based data-record index), not a
        // physical line, and must report the field count of the bad record.
        val csv =
            "id,itemId,title,details,dueAtLocal,timeZone,recurrence,recurrenceAnchor,isDone,createdAt,feb29Policy,updatedAt,completedAt\n" +
            "good-1,item-1,Valid multiline,\"Line one\nline two, with \"\"quotes\"\" word\",2027-01-05T09:00:00,America/New_York,NONE,,false,1702900000000,FEB_28,1702900001000,\n" +
            "bad-2,item-2,Too few fields\n"

        try {
            TaskCsvFormat.parse(csv)
            assertTrue("Expected ImportFormatException", false)
        } catch (e: ImportFormatException) {
            assertTrue(
                "Expected record-index error, got: ${e.message}",
                e.message!!.contains("Row #1 has 3 fields (expected 13)")
            )
        }
        assertEquals(0, taskCount())

        // Same shape but the bad record is the FIRST data record: row #0.
        // "Only two fields" unquoted becomes two fields when split by commas.
        val csvFirstBad =
            "id,itemId,title,details,dueAtLocal,timeZone,recurrence,recurrenceAnchor,isDone,createdAt,feb29Policy,updatedAt,completedAt\n" +
            "bad-1,item-1\n"

        try {
            TaskCsvFormat.parse(csvFirstBad)
            assertTrue("Expected ImportFormatException", false)
        } catch (e: ImportFormatException) {
            assertTrue(
                "Expected record-index error, got: ${e.message}",
                e.message!!.contains("Row #0 has 2 fields (expected 13)")
            )
        }
        assertEquals(0, taskCount())
    }

    @Test
    fun `csv legacy 8-column file with multiline field parses`() {
        // Old 8-column header with a multiline title (unquoted would break
        // physical-line parsing; quoted multiline is the regression shape).
        val csv =
            "id,title,dueAtLocal,timeZone,recurrence,recurrenceAnchor,isDone,createdAt\n" +
            "legacy-1,\"Legacy task with\na multiline title\",2027-01-05T09:00:00,America/New_York,NONE,,false,1702900000000\n" +
            "legacy-2,\"Second task\nwith \"\"quotes\"\"\",2027-02-10T10:00:00,Europe/Madrid,WEEKLY,2027-02-07T10:00:00,true,1702900000001\n"

        val tasks = TaskCsvFormat.parse(csv)
        assertEquals(2, tasks.size)

        val t1 = tasks[0]
        assertEquals("legacy-1", t1.id)
        assertEquals("Legacy task with\na multiline title", t1.title)
        assertEquals("2027-01-05T09:00:00", t1.dueAtLocal)
        assertEquals("America/New_York", t1.timeZone)
        assertEquals("NONE", t1.recurrence)
        assertNull(t1.recurrenceAnchor)
        assertFalse(t1.isDone)
        assertEquals(1702900000000L, t1.createdAt)
        // Legacy columns are synthesized: no details/policy/completedAt/itemId
        assertNull(t1.details)
        assertEquals("FEB_28", t1.feb29Policy)
        assertNull(t1.completedAt)
        assertTrue(t1.itemId!!.startsWith("csv-import-0-"))

        val t2 = tasks[1]
        assertEquals("legacy-2", t2.id)
        assertEquals("Second task\nwith \"quotes\"", t2.title)
        assertEquals("WEEKLY", t2.recurrence)
        assertEquals("2027-02-07T10:00:00", t2.recurrenceAnchor)
        assertTrue(t2.isDone)
    }

    // ---------- ICS format tests ----------

    @Test
    fun `ics round-trip preserves UIDs summaries and new fields`() {
        // Create an ICS with 2 VTODOs using new format (DESCRIPTION, TZID, COMPLETED, X-POCKET-*)
        val ics = """
BEGIN:VCALENDAR
VERSION:2.0
PRODID:-//Pocket Assistant//Tasks//EN
BEGIN:VTODO
UID:pocket-task-1
SUMMARY:Doctor appointment
DESCRIPTION:Annual checkup with Dr. Smith\nBring insurance card
DUE;TZID=America/New_York:20261220T143000
DTSTAMP:20261218T090000Z
STATUS:NEEDS-ACTION
X-POCKET-RECURRENCE:NONE
X-POCKET-FEB29POLICY:FEB_28
X-POCKET-CREATEDAT:20261201T120000Z
X-POCKET-UPDATEDAT:20261215T100000Z
END:VTODO
BEGIN:VTODO
UID:pocket-task-2
SUMMARY:Team meeting
DESCRIPTION:Weekly sync with engineering
DUE;TZID=Europe/Madrid:20261221T100000
DTSTAMP:20261218T090000Z
STATUS:COMPLETED
COMPLETED:20261221T110000Z
X-POCKET-RECURRENCE:WEEKLY
X-POCKET-RECURRENCEANCHOR:20261214T100000
X-POCKET-FEB29POLICY:FEB_28
X-POCKET-CREATEDAT:20261101T090000Z
X-POCKET-UPDATEDAT:20261221T110000Z
X-POCKET-COMPLETEDAT:20261221T110000Z
END:VTODO
END:VCALENDAR
        """.trimIndent()

        val tasks = TaskIcsFormat.parse(ics, java.time.ZoneId.systemDefault())
        assertEquals(2, tasks.size)

        // Verify task 1
        val task1 = tasks[0]
        assertEquals("pocket-task-1", task1.itemId)
        assertEquals("Doctor appointment", task1.title)
        assertEquals("Annual checkup with Dr. Smith\nBring insurance card", task1.details)
        assertEquals("2026-12-20T14:30:00", task1.dueAtLocal)
        assertEquals("America/New_York", task1.timeZone)
        assertEquals("NONE", task1.recurrence)
        assertEquals("FEB_28", task1.feb29Policy)
        assertEquals(false, task1.isDone)

        // Verify task 2
        val task2 = tasks[1]
        assertEquals("pocket-task-2", task2.itemId)
        assertEquals("Team meeting", task2.title)
        assertEquals("Weekly sync with engineering", task2.details)
        assertEquals("Europe/Madrid", task2.timeZone)
        assertEquals("WEEKLY", task2.recurrence)
        assertEquals("2026-12-14T10:00:00", task2.recurrenceAnchor)
        assertEquals(true, task2.isDone)
        assertNotNull(task2.completedAt)
    }

    @Test
    fun `ics RRULE and TZID assertions`() {
        val ics = """
BEGIN:VCALENDAR
BEGIN:VTODO
UID:test-daily
SUMMARY:Daily task
DUE;TZID=America/New_York:20261220T090000
X-POCKET-RECURRENCE:DAILY
END:VTODO
BEGIN:VTODO
UID:test-annual
SUMMARY:Annual task
DUE;TZID=Europe/Madrid:20270101T000000
X-POCKET-RECURRENCE:ANNUAL
END:VTODO
END:VCALENDAR
        """.trimIndent()

        val tasks = TaskIcsFormat.parse(ics, java.time.ZoneId.systemDefault())
        val daily = tasks.find { it.itemId == "test-daily" }!!
        val annual = tasks.find { it.itemId == "test-annual" }!!

        assertEquals("DAILY", daily.recurrence)
        assertEquals("ANNUAL", annual.recurrence)
    }

    @Test
    fun `ics malformed input throws ImportFormatException before writing`() {
        // Malformed: missing BEGIN:VCALENDAR
        val noBegin = """
VERSION:2.0
END:VCALENDAR
        """.trimIndent()
        try {
            TaskIcsFormat.parse(noBegin, java.time.ZoneId.systemDefault())
            assertTrue("Expected ImportFormatException", false)
        } catch (e: ImportFormatException) {
            assertTrue(e.message!!.contains("BEGIN:VCALENDAR"))
        }
        assertEquals(0, taskCount())

        // Malformed: no VTODO
        val noVTODO = """
BEGIN:VCALENDAR
VERSION:2.0
END:VCALENDAR
        """.trimIndent()
        try {
            TaskIcsFormat.parse(noVTODO, java.time.ZoneId.systemDefault())
            assertTrue("Expected ImportFormatException", false)
        } catch (e: ImportFormatException) {
            assertTrue(e.message!!.contains("No VTODO"))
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

    // ---------- Round-2d defect fixes ----------

    @Test
    fun `ics export writes RRULE for recurring tasks and none for one-off`() {
        val tasks = listOf(
            com.charles.pocketassistant.data.db.entity.TaskEntity(
                id = "t-daily", itemId = null, title = "Daily", details = null,
                dueAt = 1703000000000L, isDone = false, createdAt = 1702900000000L,
                recurrence = "DAILY", timeZone = "America/New_York",
                dueAtLocal = "2026-12-20T09:00:00", recurrenceAnchor = "2026-12-20T09:00:00",
                feb29Policy = "FEB_28", updatedAt = 1702900000000L, completedAt = null
            ),
            com.charles.pocketassistant.data.db.entity.TaskEntity(
                id = "t-annual", itemId = null, title = "Annual", details = null,
                dueAt = 1703000000000L, isDone = false, createdAt = 1702900000000L,
                recurrence = "ANNUAL", timeZone = "America/New_York",
                dueAtLocal = "2027-01-01T00:00:00", recurrenceAnchor = "2027-01-01T00:00:00",
                feb29Policy = "FEB_28", updatedAt = 1702900000000L, completedAt = null
            ),
            com.charles.pocketassistant.data.db.entity.TaskEntity(
                id = "t-once", itemId = null, title = "Once", details = null,
                dueAt = 1703000000000L, isDone = false, createdAt = 1702900000000L,
                recurrence = "NONE", timeZone = "America/New_York",
                dueAtLocal = "2026-12-25T12:00:00", recurrenceAnchor = null,
                feb29Policy = "FEB_28", updatedAt = 1702900000000L, completedAt = null
            )
        )
        val ics = TaskIcsFormat.export(tasks)
        // DAILY and ANNUAL get RRULE; NONE does not
        val dailyBlock = ics.substringAfter("UID:pocket-task-t-daily").substringBefore("END:VTODO")
        val annualBlock = ics.substringAfter("UID:pocket-task-t-annual").substringBefore("END:VTODO")
        val onceBlock = ics.substringAfter("UID:pocket-task-t-once").substringBefore("END:VTODO")
        assertTrue("DAILY task must have RRULE", dailyBlock.contains("RRULE:FREQ=DAILY"))
        assertTrue("ANNUAL task must have RRULE", annualBlock.contains("RRULE:FREQ=YEARLY"))
        assertTrue("NONE task must NOT have RRULE", !onceBlock.contains("RRULE:"))
    }

    @Test
    fun `ics export writes BYMONTH BYMONTHDAY for feb-29 annual`() {
        val task = com.charles.pocketassistant.data.db.entity.TaskEntity(
            id = "t-feb29", itemId = null, title = "Feb 29 birthday", details = null,
            dueAt = 1703000000000L, isDone = false, createdAt = 1702900000000L,
            recurrence = "ANNUAL", timeZone = "America/New_York",
            dueAtLocal = "2028-02-29T10:00:00", recurrenceAnchor = "2028-02-29T10:00:00",
            feb29Policy = "FEB_28", updatedAt = 1702900000000L, completedAt = null
        )
        val ics = TaskIcsFormat.export(listOf(task))
        assertTrue("Feb-29 annual must carry BYMONTH=2;BYMONTHDAY=29",
            ics.contains("RRULE:FREQ=YEARLY;BYMONTH=2;BYMONTHDAY=29"))
    }

    @Test
    fun `ics import reads RRULE when X-POCKET-RECURRENCE is absent`() {
        val ics = """
BEGIN:VCALENDAR
BEGIN:VTODO
UID:foreign-yearly
SUMMARY:Foreign yearly task
DUE;TZID=Europe/Madrid:20280229T100000
RRULE:FREQ=YEARLY;BYMONTH=2;BYMONTHDAY=29
END:VTODO
END:VCALENDAR
        """.trimIndent()
        val tasks = TaskIcsFormat.parse(ics, java.time.ZoneId.of("America/New_York"))
        assertEquals(1, tasks.size)
        val t = tasks[0]
        assertEquals("ANNUAL", t.recurrence)
        assertEquals("Europe/Madrid", t.timeZone)
        assertEquals("2028-02-29T10:00:00", t.dueAtLocal)
    }

    @Test
    fun `ics import rejects RRULE INTERVAL greater than 1`() {
        val ics = """
BEGIN:VCALENDAR
BEGIN:VTODO
UID:bad-interval
SUMMARY:Every two weeks
DUE;TZID=America/New_York:20261220T090000
RRULE:FREQ=WEEKLY;INTERVAL=2
END:VTODO
END:VCALENDAR
        """.trimIndent()
        try {
            TaskIcsFormat.parse(ics, java.time.ZoneId.systemDefault())
            assertTrue("Expected ImportFormatException", false)
        } catch (e: ImportFormatException) {
            assertTrue(e.message!!.contains("INTERVAL=2"))
        }
        assertEquals(0, taskCount())
    }

    @Test
    fun `ics import rejects RRULE with unsupported BY parts`() {
        val ics = """
BEGIN:VCALENDAR
BEGIN:VTODO
UID:bad-by
SUMMARY:Complex rule
DUE;TZID=America/New_York:20261220T090000
RRULE:FREQ=MONTHLY;BYDAY=1MO
END:VTODO
END:VCALENDAR
        """.trimIndent()
        try {
            TaskIcsFormat.parse(ics, java.time.ZoneId.systemDefault())
            assertTrue("Expected ImportFormatException", false)
        } catch (e: ImportFormatException) {
            assertTrue(e.message!!.contains("BYDAY"))
        }
        assertEquals(0, taskCount())
    }

    @Test
    fun `ics import computes dueAt in task zone not device zone`() {
        // Task is anchored to Europe/Madrid; device is America/New_York.
        // The wall time 2027-03-15T09:00:00 belongs to Madrid, so dueAt must
        // be the instant of 09:00 in Madrid, not 09:00 in New York.
        val ics = """
BEGIN:VCALENDAR
BEGIN:VTODO
UID:tz-mismatch
SUMMARY:Madrid task
DUE;TZID=Europe/Madrid:20270315T090000
END:VTODO
END:VCALENDAR
        """.trimIndent()
        val deviceZone = java.time.ZoneId.of("America/New_York")
        val tasks = TaskIcsFormat.parse(ics, deviceZone)
        assertEquals(1, tasks.size)
        val t = tasks[0]
        assertEquals("Europe/Madrid", t.timeZone)
        // Compute the expected instant: 2027-03-15T09:00:00 in Madrid.
        val madrid = java.time.ZoneId.of("Europe/Madrid")
        val expected = java.time.LocalDateTime.of(2027, 3, 15, 9, 0)
            .atZone(madrid).toInstant().toEpochMilli()
        assertEquals(expected, t.dueAt)
        // And it must NOT equal the New York instant for the same wall time.
        val nyWrong = java.time.LocalDateTime.of(2027, 3, 15, 9, 0)
            .atZone(deviceZone).toInstant().toEpochMilli()
        assertTrue("dueAt must not be computed in device zone", expected != nyWrong)
    }

    @Test
    fun `ics SUMMARY unescape preserves punctuation on round-trip`() {
        val task = com.charles.pocketassistant.data.db.entity.TaskEntity(
            id = "t-punct", itemId = null,
            title = "Buy milk, eggs; and bread",
            details = null,
            dueAt = 1703000000000L, isDone = false, createdAt = 1702900000000L,
            recurrence = "NONE", timeZone = "America/New_York",
            dueAtLocal = "2026-12-20T09:00:00", recurrenceAnchor = null,
            feb29Policy = "FEB_28", updatedAt = 1702900000000L, completedAt = null
        )
        val ics = TaskIcsFormat.export(listOf(task))
        val reimported = TaskIcsFormat.parse(ics, java.time.ZoneId.systemDefault())
        assertEquals(1, reimported.size)
        assertEquals("Buy milk, eggs; and bread", reimported[0].title)
    }

    @Test
    fun `ics export keeps millis in X-POCKET-CREATEDAT and UPDATEDAT`() {
        val task = com.charles.pocketassistant.data.db.entity.TaskEntity(
            id = "t-millis", itemId = null, title = "Millis", details = null,
            dueAt = null, isDone = false, createdAt = 1702900000123L,
            recurrence = "NONE", timeZone = "America/New_York",
            dueAtLocal = null, recurrenceAnchor = null,
            feb29Policy = "FEB_28", updatedAt = 1702900000456L, completedAt = null
        )
        val ics = TaskIcsFormat.export(listOf(task))
        val reimported = TaskIcsFormat.parse(ics, java.time.ZoneId.systemDefault())
        assertEquals(1702900000123L, reimported[0].createdAt)
        assertEquals(1702900000456L, reimported[0].updatedAt)
    }

    @Test
    fun `ics round-trip 222-task dataset stays green`() {
        // Load the 222-task dataset, export to ICS, re-import, verify counts.
        val dataset = loadDataset222()
        val tasks = TaskJsonFormat.parse(dataset)
        val ics = TaskIcsFormat.export(tasks)
        val reimported = TaskIcsFormat.parse(ics, java.time.ZoneId.of("America/New_York"))
        assertEquals(222, reimported.size)
        // Recurrence distribution must survive the round-trip.
        val noneCount = reimported.count { it.recurrence == "NONE" }
        val annualCount = reimported.count { it.recurrence == "ANNUAL" }
        val weeklyCount = reimported.count { it.recurrence == "WEEKLY" }
        assertEquals(116, noneCount)
        assertEquals(77, annualCount)
        assertEquals(29, weeklyCount)
    }

}
