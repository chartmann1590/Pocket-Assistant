package com.charles.pocketassistant.data.db

import java.sql.DriverManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Real, non-destructive migration test for tasks v3 -> v4 (round 2).
 *
 * Runs the EXACT SQL strings the app migration uses ([TaskSchemaSql]) against
 * an in-memory SQLite database: create the v3 schema, insert rows (recurring
 * and one-off, done and open), apply the v3->v4 ALTER + backfill, then assert:
 *  - every pre-existing column value is intact,
 *  - recurrenceAnchor is backfilled from dueAtLocal for recurring rows,
 *  - one-off (recurrence = NONE) rows keep a NULL anchor,
 *  - the column exists in the migrated schema.
 *
 * Plain JVM + sqlite-jdbc (no Robolectric, no device).
 */
class TaskMigration3To4Test {

    private fun newDb() = DriverManager.getConnection("jdbc:sqlite::memory:")

    private fun java.sql.Statement.exec(sql: String) {
        addBatch(sql)
        executeBatch()
    }

    private fun migrateV3ToV4(conn: java.sql.Connection) {
        conn.createStatement().use { stmt ->
            stmt.exec(TaskSchemaSql.ALTER_TASKS_V3_TO_V4)
            stmt.exec(TaskSchemaSql.BACKFILL_RECURRENCE_ANCHOR_V3_TO_V4)
        }
    }

    private fun insertV3Row(
        conn: java.sql.Connection,
        id: String,
        recurrence: String,
        dueAtLocal: String?,
        isDone: Int = 0,
        completedAt: Long? = null
    ) {
        conn.createStatement().use { stmt ->
            stmt.exec(
                "INSERT INTO tasks (id, itemId, title, details, dueAt, isDone, createdAt, " +
                    "recurrence, timeZone, dueAtLocal, feb29Policy, updatedAt, completedAt) VALUES " +
                    "('$id', NULL, 'Task $id', 'note $id', 1750000000000, $isDone, 1749000000000, " +
                    "'$recurrence', 'America/New_York', ${dueAtLocal?.let { "'$it'" } ?: "NULL"}, " +
                    "'FEB_28', 1749000000000, ${completedAt?.toString() ?: "NULL"})"
            )
        }
    }

    @Test
    fun `v3 rows survive migration with all old column values intact`() {
        newDb().use { conn ->
            conn.createStatement().use { stmt ->
                stmt.exec(TaskSchemaSql.CREATE_TASKS_V3)
                insertV3Row(conn, "t1", "WEEKLY", "2026-07-10T09:00:00")
                insertV3Row(conn, "t2", "MONTHLY", "2026-01-31T09:00:00")
                insertV3Row(conn, "t3", "ANNUAL", "2028-02-29T09:00:00", isDone = 1, completedAt = 5000L)
                insertV3Row(conn, "t4", "NONE", "2026-08-01T09:00:00")
                insertV3Row(conn, "t5", "NONE", null) // NULL-heavy legacy row
            }
            migrateV3ToV4(conn)

            conn.createStatement().use { stmt ->
                val rs = stmt.executeQuery("SELECT * FROM tasks ORDER BY id")
                val rows = mutableListOf<Map<String, Any?>>()
                val cols = (1..rs.metaData.columnCount).map { rs.metaData.getColumnName(it) }
                while (rs.next()) {
                    rows += cols.associateWith { c -> rs.getObject(c) }
                }
                assertEquals(5, rows.size)

                val t1 = rows[0]
                assertEquals("t1", t1["id"])
                assertEquals("Task t1", t1["title"])
                assertEquals("note t1", t1["details"])
                assertEquals(1750000000000L, t1["dueAt"])
                assertEquals(0, t1["isDone"])
                assertEquals(1749000000000L, t1["createdAt"])
                assertEquals("WEEKLY", t1["recurrence"])
                assertEquals("America/New_York", t1["timeZone"])
                assertEquals("2026-07-10T09:00:00", t1["dueAtLocal"])
                assertEquals("FEB_28", t1["feb29Policy"])
                assertEquals(1749000000000L, t1["updatedAt"])
                assertNull(t1["completedAt"])
                // New column, backfilled from dueAtLocal:
                assertEquals("2026-07-10T09:00:00", t1["recurrenceAnchor"])

                val t2 = rows[1]
                assertEquals("MONTHLY", t2["recurrence"])
                assertEquals("2026-01-31T09:00:00", t2["recurrenceAnchor"])

                val t3 = rows[2]
                assertEquals("ANNUAL", t3["recurrence"])
                assertEquals("2028-02-29T09:00:00", t3["recurrenceAnchor"])
                assertEquals(1, t3["isDone"])
                assertEquals(5000L, (t3["completedAt"] as Number).toLong())

                // One-off rows: NULL anchor (backfill only touches recurrence != 'NONE').
                val t4 = rows[3]
                assertEquals("NONE", t4["recurrence"])
                assertNull(t4["recurrenceAnchor"])
                val t5 = rows[4]
                assertEquals("NONE", t5["recurrence"])
                assertNull(t5["dueAtLocal"])
                assertNull(t5["recurrenceAnchor"])
            }
        }
    }

    @Test
    fun `migrated schema has recurrenceAnchor column`() {
        newDb().use { conn ->
            conn.createStatement().use { stmt ->
                stmt.exec(TaskSchemaSql.CREATE_TASKS_V3)
                migrateV3ToV4(conn)
                val rs = stmt.executeQuery("PRAGMA table_info(tasks)")
                val names = mutableListOf<String>()
                while (rs.next()) names += rs.getString("name")
                assertTrue("recurrenceAnchor missing from $names", names.contains("recurrenceAnchor"))
            }
        }
    }

    @Test
    fun `migrated recurring row can be updated without losing anchor`() {
        newDb().use { conn ->
            conn.createStatement().use { stmt ->
                stmt.exec(TaskSchemaSql.CREATE_TASKS_V3)
                insertV3Row(conn, "t6", "ANNUAL", "2028-02-29T09:00:00")
            }
            migrateV3ToV4(conn)
            conn.createStatement().use { stmt ->
                stmt.exec(
                    "UPDATE tasks SET dueAt = 1800000000000, dueAtLocal = '2029-02-28T09:00:00', " +
                        "updatedAt = 1800000000000 WHERE id = 't6'"
                )
                val rs = stmt.executeQuery("SELECT * FROM tasks WHERE id = 't6'")
                assertTrue(rs.next())
                assertEquals("2029-02-28T09:00:00", rs.getString("dueAtLocal"))
                assertEquals(
                    "anchor must survive a due-date update",
                    "2028-02-29T09:00:00",
                    rs.getString("recurrenceAnchor")
                )
            }
        }
    }

    @Test
    fun `migration is idempotent-safe on empty table`() {
        newDb().use { conn ->
            conn.createStatement().use { stmt ->
                stmt.exec(TaskSchemaSql.CREATE_TASKS_V3)
            }
            migrateV3ToV4(conn)
            conn.createStatement().use { stmt ->
                val rs = stmt.executeQuery("SELECT COUNT(*) FROM tasks")
                assertTrue(rs.next())
                assertEquals(0, rs.getInt(1))
            }
        }
    }
}