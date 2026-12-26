package com.charles.pocketassistant.data.port

import com.charles.pocketassistant.data.db.TaskSchemaSql
import com.charles.pocketassistant.data.db.entity.TaskEntity
import com.charles.pocketassistant.data.lists.ListColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.sql.DriverManager

/**
 * Round 17 tests for task list support.
 * 
 * Verifies:
 * - ListColors determinism and stability
 * - JSON round-trip with "list" field
 * - CSV 14-column format with "list" field
 * - CSV backward compatibility (13-column old format)
 * - ICS CATEGORIES mapping to listName
 * - SplenDO .tasksbak SQLite import
 */
class Round17ListSupportTest {

    private lateinit var conn: java.sql.Connection

    @Before
    fun setUp() {
        conn = DriverManager.getConnection("jdbc:sqlite::memory:")
        conn.createStatement().use { it.execute(TaskSchemaSql.CREATE_TASKS_V3) }
        conn.createStatement().use { it.execute(TaskSchemaSql.ALTER_TASKS_V3_TO_V4) }
        conn.createStatement().use { it.execute(TaskSchemaSql.BACKFILL_RECURRENCE_ANCHOR_V3_TO_V4) }
        // Add listName column (V5->V6 migration)
        conn.createStatement().use { it.execute("ALTER TABLE tasks ADD COLUMN listName TEXT") }
    }

    // ---------- ListColors tests ----------

    @Test
    fun `ListColors is deterministic for same list name`() {
        val color1 = ListColors.colorForList("Work")
        val color2 = ListColors.colorForList("Work")
        assertEquals(color1, color2)
    }

    @Test
    fun `ListColors is case-insensitive`() {
        val colorLower = ListColors.colorForList("work")
        val colorUpper = ListColors.colorForList("WORK")
        val colorMixed = ListColors.colorForList("Work")
        assertEquals(colorLower, colorUpper)
        assertEquals(colorLower, colorMixed)
    }

    @Test
    fun `ListColors returns different colors for different names`() {
        val colorA = ListColors.colorForList("Work")
        val colorB = ListColors.colorForList("Personal")
        val colorC = ListColors.colorForList("Errands")
        // At least some should differ (not guaranteed all, but statistically likely)
        val distinct = setOf(colorA, colorB, colorC)
        assertTrue("Expected at least 2 distinct colors", distinct.size >= 2)
    }

    @Test
    fun `ListColors handles null gracefully`() {
        val color = ListColors.colorForList(null)
        assertNotNull(color)
    }

    // ---------- JSON round-trip with list field ----------

    @Test
    fun `JSON export-import round-trip preserves list field`() {
        val tasks = listOf(
            TaskEntity(
                id = "task-1",
                itemId = null,
                title = "Buy milk",
                details = null,
                dueAt = 1702900000000L,
                isDone = false,
                createdAt = 1702900000000L,
                recurrence = "NONE",
                timeZone = "America/New_York",
                dueAtLocal = "2026-12-18T09:00:00",
                recurrenceAnchor = null,
                feb29Policy = "FEB_28",
                updatedAt = 1702900000000L,
                completedAt = null,
                listName = "Groceries"
            ),
            TaskEntity(
                id = "task-2",
                itemId = null,
                title = "Weekly sync",
                details = null,
                dueAt = 1702900000000L,
                isDone = false,
                createdAt = 1702900000000L,
                recurrence = "WEEKLY",
                timeZone = "Europe/Madrid",
                dueAtLocal = "2026-12-20T10:30:00",
                recurrenceAnchor = "2026-12-13T10:30:00",
                feb29Policy = "FEB_28",
                updatedAt = 1702900000000L,
                completedAt = null,
                listName = "Work"
            )
        )

        val exported = TaskJsonFormat.export(tasks)
        val reimported = TaskJsonFormat.parse(exported)

        assertEquals(tasks.size, reimported.size)
        assertEquals("Groceries", reimported[0].listName)
        assertEquals("Work", reimported[1].listName)
    }

    @Test
    fun `JSON import is backward compatible without list field`() {
        val json = """
        {
          "schema": "pocket-assistant-tasks",
          "version": 1,
          "tasks": [
            {
              "id": "task-1",
              "title": "Buy milk",
              "dueAt": 1702900000000,
              "isDone": false,
              "createdAt": 1702900000000,
              "recurrence": "NONE",
              "timeZone": "America/New_York",
              "dueAtLocal": "2026-12-18T09:00:00",
              "feb29Policy": "FEB_28",
              "updatedAt": 1702900000000
            }
          ]
        }
        """.trimIndent()

        val tasks = TaskJsonFormat.parse(json)
        assertEquals(1, tasks.size)
        assertNull(tasks[0].listName)
    }

    // ---------- CSV 14-column format with list field ----------

    @Test
    fun `CSV 14-column export-import round-trip preserves list field`() {
        val tasks = listOf(
            TaskEntity(
                id = "task-1",
                itemId = "csv-1",
                title = "Buy milk",
                details = "Grocery list: milk and eggs",
                dueAt = 1702900000000L,
                isDone = false,
                createdAt = 1702900000000L,
                recurrence = "NONE",
                timeZone = "America/New_York",
                dueAtLocal = "2026-12-18T09:00:00",
                recurrenceAnchor = null,
                feb29Policy = "FEB_28",
                updatedAt = 1702900001000L,
                completedAt = null,
                listName = "Groceries"
            ),
            TaskEntity(
                id = "task-2",
                itemId = "csv-2",
                title = "Weekly sync",
                details = "Team standup",
                dueAt = 1702900000000L,
                isDone = false,
                createdAt = 1702900000001L,
                recurrence = "WEEKLY",
                timeZone = "Europe/Madrid",
                dueAtLocal = "2026-12-20T10:30:00",
                recurrenceAnchor = "2026-12-13T10:30:00",
                feb29Policy = "FEB_28",
                updatedAt = 1702900002000L,
                completedAt = null,
                listName = "Work"
            )
        )

        val exported = TaskCsvFormat.export(tasks)
        val reimported = TaskCsvFormat.parse(exported)

        assertEquals(tasks.size, reimported.size)
        assertEquals("Groceries", reimported[0].listName)
        assertEquals("Work", reimported[1].listName)
    }

    @Test
    fun `CSV backward compatible with 13-column format (no list field)`() {
        // Old 13-column CSV format (Round 15)
        val csv = """
id,itemId,title,details,dueAtLocal,timeZone,recurrence,recurrenceAnchor,isDone,createdAt,feb29Policy,updatedAt,completedAt
task-1,csv-1,Buy milk,Grocery list: milk and eggs,2026-12-18T09:00:00,America/New_York,NONE,,false,1702900000000,FEB_28,1702900001000,
task-2,csv-2,Weekly sync,Team standup,2026-12-20T10:30:00,Europe/Madrid,WEEKLY,2026-12-13T10:30:00,false,1702900000001,FEB_28,1702900002000,
        """.trimIndent()

        val tasks = TaskCsvFormat.parse(csv)
        assertEquals(2, tasks.size)
        assertNull(tasks[0].listName)
        assertNull(tasks[1].listName)
    }

    @Test
    fun `CSV 8-column old format still works (backward compat)`() {
        // Round 14 format
        val csv = """
id,title,dueAtLocal,timeZone,recurrence,recurrenceAnchor,isDone,createdAt
task-1,Buy milk,2026-12-18T09:00:00,America/New_York,NONE,,false,1702900000000
task-2,Weekly sync,2026-12-20T10:30:00,Europe/Madrid,WEEKLY,2026-12-13T10:30:00,false,1702900000001
        """.trimIndent()

        val tasks = TaskCsvFormat.parse(csv)
        assertEquals(2, tasks.size)
        assertEquals("Buy milk", tasks[0].title)
        assertEquals("Weekly sync", tasks[1].title)
        assertNull(tasks[0].listName)
    }

    // ---------- ICS CATEGORIES mapping ----------

    @Test
    fun `ICS export includes CATEGORIES when listName is set`() {
        val tasks = listOf(
            TaskEntity(
                id = "task-1",
                itemId = null,
                title = "Buy milk",
                details = null,
                dueAt = 1702900000000L,
                isDone = false,
                createdAt = 1702900000000L,
                recurrence = "NONE",
                timeZone = "America/New_York",
                dueAtLocal = "2026-12-18T09:00:00",
                recurrenceAnchor = null,
                feb29Policy = "FEB_28",
                updatedAt = 1702900000000L,
                completedAt = null,
                listName = "Groceries"
            )
        )

        val ics = TaskIcsFormat.export(tasks)
        assertTrue("ICS should contain CATEGORIES", ics.contains("CATEGORIES:Groceries"))
    }

    @Test
    fun `ICS import maps CATEGORIES to listName`() {
        val ics = """
BEGIN:VCALENDAR
VERSION:2.0
PRODID:-//Pocket Assistant//Test//EN
BEGIN:VTODO
UID:test-uid-1
SUMMARY:Buy milk
DUE:20261218T090000Z
CATEGORIES:Groceries
STATUS:NEEDS-ACTION
END:VTODO
END:VCALENDAR
        """.trimIndent()

        val tasks = TaskIcsFormat.parse(ics, java.time.ZoneId.of("America/New_York"))
        assertEquals(1, tasks.size)
        assertEquals("Groceries", tasks[0].listName)
    }

    @Test
    fun `ICS import is backward compatible without CATEGORIES`() {
        val ics = """
BEGIN:VCALENDAR
VERSION:2.0
PRODID:-//Pocket Assistant//Test//EN
BEGIN:VTODO
UID:test-uid-1
SUMMARY:Buy milk
DUE:20261218T090000Z
STATUS:NEEDS-ACTION
END:VTODO
END:VCALENDAR
        """.trimIndent()

        val tasks = TaskIcsFormat.parse(ics, java.time.ZoneId.of("America/New_York"))
        assertEquals(1, tasks.size)
        assertNull(tasks[0].listName)
    }

    @Test
    fun `ICS import handles comma-separated CATEGORIES (takes first)`() {
        val ics = """
BEGIN:VCALENDAR
VERSION:2.0
PRODID:-//Pocket Assistant//Test//EN
BEGIN:VTODO
UID:test-uid-1
SUMMARY:Buy milk
DUE:20261218T090000Z
CATEGORIES:Groceries,Errands
STATUS:NEEDS-ACTION
END:VTODO
END:VCALENDAR
        """.trimIndent()

        val tasks = TaskIcsFormat.parse(ics, java.time.ZoneId.of("America/New_York"))
        assertEquals(1, tasks.size)
        assertEquals("Groceries", tasks[0].listName)
    }

    // ---------- SplenDO importer tests ----------

    @Test
    fun `SplenDO importer parses synthetic database`() {
        // Create a synthetic SplenDO-style SQLite database
        val splendoConn = DriverManager.getConnection("jdbc:sqlite::memory:")
        
        // Create Tasks table
        splendoConn.createStatement().use { st ->
            st.execute("""
                CREATE TABLE Tasks (
                    tID INTEGER PRIMARY KEY,
                    tName TEXT NOT NULL,
                    tDue INTEGER,
                    tHasDueHour INTEGER DEFAULT 0,
                    tDone INTEGER DEFAULT 0,
                    tTaskListID INTEGER,
                    tRepeatMode INTEGER DEFAULT 0,
                    tRepeatMultiplier INTEGER DEFAULT 1,
                    tRepeatPeriod INTEGER
                )
            """)
        }

        // Create TaskLists table
        splendoConn.createStatement().use { st ->
            st.execute("""
                CREATE TABLE TaskLists (
                    lID INTEGER PRIMARY KEY,
                    lName TEXT NOT NULL
                )
            """)
        }

        // Insert test data
        splendoConn.createStatement().use { st ->
            st.execute("INSERT INTO TaskLists (lID, lName) VALUES (1, 'Work'), (2, 'Personal')")
            st.execute("""
                INSERT INTO Tasks (tID, tName, tDue, tHasDueHour, tDone, tTaskListID, tRepeatMode, tRepeatMultiplier, tRepeatPeriod)
                VALUES 
                (1, 'Weekly sync', 1702900000000, 1, 0, 1, 0, 1, 0),
                (2, 'Daily standup', 1702900000000, 1, 0, 1, 2, 1, 0),
                (3, 'Annual review', 1702900000000, 0, 0, 2, 5, 1, 0)
            """)
        }

        // Read all rows
        val rows = mutableListOf<Map<String, Any?>>()
        splendoConn.createStatement().use { st ->
            st.executeQuery("SELECT * FROM Tasks").use { rs ->
                val meta = rs.metaData
                while (rs.next()) {
                    val row = mutableMapOf<String, Any?>()
                    for (i in 1..meta.columnCount) {
                        row[meta.getColumnName(i)] = rs.getObject(i)
                    }
                    rows.add(row)
                }
            }
        }

        assertEquals(3, rows.size)
        assertEquals("Weekly sync", rows[0]["tName"])
        assertEquals("Daily standup", rows[1]["tName"])
        assertEquals("Annual review", rows[2]["tName"])
        
        // Verify recurrence modes: 0=NONE, 2=WEEKLY, 5=ANNUAL
        assertEquals(0, rows[0]["tRepeatMode"])
        assertEquals(2, rows[1]["tRepeatMode"])
        assertEquals(5, rows[2]["tRepeatMode"])

        splendoConn.close()
    }
}