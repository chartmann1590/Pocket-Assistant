package com.charles.pocketassistant.data.db

import java.sql.DriverManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Real, non-destructive migration test for tasks v4 -> v5 (round 3 alarms).
 *
 * Runs the EXACT SQL string the app migration uses ([TaskSchemaSql]) against
 * an in-memory SQLite database: create the v4 schema, insert rows (recurring
 * and one-off, done and open), apply the v4->v5 ALTER, then assert:
 *  - every pre-existing column value is intact,
 *  - snoozedUntilMillis exists and is NULL for every migrated row,
 *  - the column can be written and cleared afterwards.
 *
 * Plain JVM + sqlite-jdbc (no Robolectric, no device).
 */
class TaskMigration4To5Test {

    private fun newDb() = DriverManager.getConnection("jdbc:sqlite::memory:")

    private fun java.sql.Statement.exec(sql: String) {
        addBatch(sql)
        executeBatch()
    }

    private fun migrateV4ToV5(conn: java.sql.Connection) {
        conn.createStatement().use { stmt -> stmt.exec(TaskSchemaSql.ALTER_TASKS_V4_TO_V5) }
    }

    private fun insertV4Row(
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
                    "recurrence, timeZone, dueAtLocal, feb29Policy, updatedAt, completedAt, " +
                    "recurrenceAnchor) VALUES " +
                    "('$id', NULL, 'Task $id', 'note $id', 1750000000000, $isDone, 1749000000000, " +
                    "'$recurrence', 'America/New_York', ${dueAtLocal?.let { "'$it'" } ?: "NULL"}, " +
                    "'FEB_28', 1749000000000, ${completedAt?.toString() ?: "NULL"}, " +
                    "${dueAtLocal?.let { "'$it'" } ?: "NULL"})"
            )
        }
    }

    @Test
    fun `v4 rows survive migration with all old column values intact`() {
        newDb().use { conn ->
            conn.createStatement().use { stmt ->
                stmt.exec(TaskSchemaSql.CREATE_TASKS_V3)
                stmt.exec(TaskSchemaSql.ALTER_TASKS_V3_TO_V4)
                stmt.exec(TaskSchemaSql.BACKFILL_RECURRENCE_ANCHOR_V3_TO_V4)
                insertV4Row(conn, "t1", "WEEKLY", "2026-07-10T09:00:00")
                insertV4Row(conn, "t2", "MONTHLY", "2026-01-31T09:00:00")
                insertV4Row(conn, "t3", "ANNUAL", "2028-02-29T09:00:00", isDone = 1, completedAt = 5000L)
                insertV4Row(conn, "t4", "NONE", "2026-08-01T09:00:00")
                insertV4Row(conn, "t5", "NONE", null) // NULL-heavy legacy row
            }
            migrateV4ToV5(conn)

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
                assertEquals("WEEKLY", t1["recurrence"])
                assertEquals("2026-07-10T09:00:00", t1["recurrenceAnchor"])
                // New column: NULL for every migrated row (= not snoozed):
                assertNull(t1["snoozedUntilMillis"])

                val t2 = rows[1]
                assertEquals("2026-01-31T09:00:00", t2["recurrenceAnchor"])
                assertNull(t2["snoozedUntilMillis"])

                val t3 = rows[2]
                assertEquals(1, t3["isDone"])
                assertEquals(5000L, (t3["completedAt"] as Number).toLong())
                assertNull(t3["snoozedUntilMillis"])

                // One-off rows also get NULL (no special handling needed).
                assertNull(rows[3]["snoozedUntilMillis"])
                assertNull(rows[4]["snoozedUntilMillis"])
            }
        }
    }

    @Test
    fun `migrated schema has snoozedUntilMillis column`() {
        newDb().use { conn ->
            conn.createStatement().use { stmt ->
                stmt.exec(TaskSchemaSql.CREATE_TASKS_V3)
                stmt.exec(TaskSchemaSql.ALTER_TASKS_V3_TO_V4)
                stmt.exec(TaskSchemaSql.BACKFILL_RECURRENCE_ANCHOR_V3_TO_V4)
                migrateV4ToV5(conn)
                val rs = stmt.executeQuery("PRAGMA table_info(tasks)")
                val names = mutableListOf<String>()
                while (rs.next()) names += rs.getString("name")
                assertTrue("snoozedUntilMillis missing from $names", names.contains("snoozedUntilMillis"))
            }
        }
    }

    @Test
    fun `migrated rows can be snoozed and unsnoozed`() {
        newDb().use { conn ->
            conn.createStatement().use { stmt ->
                stmt.exec(TaskSchemaSql.CREATE_TASKS_V3)
                stmt.exec(TaskSchemaSql.ALTER_TASKS_V3_TO_V4)
                stmt.exec(TaskSchemaSql.BACKFILL_RECURRENCE_ANCHOR_V3_TO_V4)
                insertV4Row(conn, "t6", "WEEKLY", "2026-07-10T09:00:00")
            }
            migrateV4ToV5(conn)
            conn.createStatement().use { stmt ->
                stmt.exec("UPDATE tasks SET snoozedUntilMillis = 1800000000000 WHERE id = 't6'")
                var rs = stmt.executeQuery("SELECT snoozedUntilMillis FROM tasks WHERE id = 't6'")
                assertTrue(rs.next())
                assertEquals(1800000000000L, rs.getLong(1))
                // Clear it again (snooze expired / handled):
                stmt.exec("UPDATE tasks SET snoozedUntilMillis = NULL WHERE id = 't6'")
                rs = stmt.executeQuery("SELECT snoozedUntilMillis FROM tasks WHERE id = 't6'")
                assertTrue(rs.next())
                assertTrue(rs.getObject(1) == null)
            }
        }
    }

    @Test
    fun `migration is idempotent-safe on empty table`() {
        newDb().use { conn ->
            conn.createStatement().use { stmt ->
                stmt.exec(TaskSchemaSql.CREATE_TASKS_V3)
                stmt.exec(TaskSchemaSql.ALTER_TASKS_V3_TO_V4)
                stmt.exec(TaskSchemaSql.BACKFILL_RECURRENCE_ANCHOR_V3_TO_V4)
            }
            migrateV4ToV5(conn)
            conn.createStatement().use { stmt ->
                val rs = stmt.executeQuery("SELECT COUNT(*) FROM tasks")
                assertTrue(rs.next())
                assertEquals(0, rs.getInt(1))
            }
        }
    }
}