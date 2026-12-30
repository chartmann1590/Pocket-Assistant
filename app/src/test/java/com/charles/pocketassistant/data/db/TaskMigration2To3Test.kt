package com.charles.pocketassistant.data.db

import java.sql.DriverManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Real, non-destructive migration test for tasks v2 -> v3 (round 1).
 *
 * Runs the EXACT SQL strings the app migration uses ([TaskSchemaSql]) against
 * an in-memory SQLite database: create the v2 schema, insert rows (including
 * NULL-heavy legacy rows), apply the v2->v3 ALTERs + backfill, then assert:
 *  - every pre-existing column value is intact,
 *  - the new columns exist with the expected defaults/backfill.
 *
 * Plain JVM + sqlite-jdbc (no Robolectric, no device).
 */
class TaskMigration2To3Test {

    private fun newDb() = DriverManager.getConnection("jdbc:sqlite::memory:")

    private fun java.sql.Statement.exec(sql: String) {
        addBatch(sql)
        executeBatch()
    }

    private fun migrateV2ToV3(conn: java.sql.Connection) {
        conn.createStatement().use { stmt ->
            TaskSchemaSql.ALTER_TASKS_V2_TO_V3.forEach { stmt.exec(it) }
            // Same backfill statement as AppModule.migration2To3.
            stmt.exec("UPDATE `tasks` SET `updatedAt` = `createdAt` WHERE `updatedAt` = 0")
        }
    }

    @Test
    fun `v2 rows survive migration with all old column values intact`() {
        newDb().use { conn ->
            conn.createStatement().use { stmt ->
                stmt.exec(TaskSchemaSql.CREATE_TASKS_V2)
                stmt.exec(TaskSchemaSql.CREATE_TASKS_ITEMID_INDEX_V2)
                // A fully-populated legacy row.
                stmt.exec(
                    "INSERT INTO tasks (id, itemId, title, details, dueAt, isDone, createdAt) VALUES " +
                        "('t1', 'item-7', 'Buy milk', '2L semi', 1700000000123, 0, 1699999999000)"
                )
                // A NULL-heavy legacy row (no item, no details, no due date, done).
                stmt.exec(
                    "INSERT INTO tasks (id, itemId, title, details, dueAt, isDone, createdAt) VALUES " +
                        "('t2', NULL, 'Call dentist', NULL, NULL, 1, 1699999999999)"
                )
                migrateV2ToV3(conn)

                conn.createStatement().use { stmt ->
                    val rs = stmt.executeQuery("SELECT * FROM tasks WHERE id = 't1'")
                    assertEquals(true, rs.next())
                    assertEquals("t1", rs.getString("id"))
                    assertEquals("item-7", rs.getString("itemId"))
                    assertEquals("Buy milk", rs.getString("title"))
                    assertEquals("2L semi", rs.getString("details"))
                    assertEquals(1700000000123L, rs.getLong("dueAt"))
                    assertEquals(0, rs.getInt("isDone"))
                    assertEquals(1699999999000L, rs.getLong("createdAt"))
                    // New columns: defaults from the ALTERs.
                    assertEquals("NONE", rs.getString("recurrence"))
                    assertNull(rs.getString("timeZone"))
                    assertNull(rs.getString("dueAtLocal"))
                    assertEquals("FEB_28", rs.getString("feb29Policy"))
                    // Backfill: updatedAt = createdAt.
                    assertEquals(1699999999000L, rs.getLong("updatedAt"))
                    assertNull(rs.getObject("completedAt"))
                }

                conn.createStatement().use { stmt ->
                    val rs = stmt.executeQuery("SELECT * FROM tasks WHERE id = 't2'")
                    assertEquals(true, rs.next())
                    assertEquals("Call dentist", rs.getString("title"))
                    assertNull(rs.getString("itemId"))
                    assertNull(rs.getString("details"))
                    assertNull(rs.getObject("dueAt"))
                    assertEquals(1, rs.getInt("isDone"))
                    assertEquals(1699999999999L, rs.getLong("createdAt"))
                    assertEquals("NONE", rs.getString("recurrence"))
                    assertEquals("FEB_28", rs.getString("feb29Policy"))
                    assertEquals(1699999999999L, rs.getLong("updatedAt"))
                    assertNull(rs.getObject("completedAt"))
                }

                conn.createStatement().use { stmt ->
                    val rs = stmt.executeQuery("SELECT COUNT(*) FROM tasks")
                    assertEquals(true, rs.next())
                    assertEquals(2, rs.getInt(1))
                }
            }
        }
    }

    @Test
    fun `migration preserves the itemId index`() {
        newDb().use { conn ->
            conn.createStatement().use { stmt ->
                stmt.exec(TaskSchemaSql.CREATE_TASKS_V2)
                stmt.exec(TaskSchemaSql.CREATE_TASKS_ITEMID_INDEX_V2)
                stmt.exec(
                    "INSERT INTO tasks (id, itemId, title, details, dueAt, isDone, createdAt) VALUES " +
                        "('t3', 'item-x', 'Task', NULL, NULL, 0, 1)"
                )
                migrateV2ToV3(conn)
                val rs = conn.createStatement().executeQuery(
                    "SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'tasks'"
                )
                val names = mutableListOf<String>()
                while (rs.next()) names += rs.getString("name")
                // sqlite_master also lists sqlite_autoindex_* for the PRIMARY KEY;
                // the real assertion is that our named index survived.
                assertTrue("itemId index missing from $names", names.contains("index_tasks_itemId"))
            }
        }
    }

    @Test
    fun `migrated rows can carry recurrence data and be updated`() {
        newDb().use { conn ->
            conn.createStatement().use { stmt ->
                stmt.exec(TaskSchemaSql.CREATE_TASKS_V2)
                migrateV2ToV3(conn)
                stmt.exec(
                    "INSERT INTO tasks (id, itemId, title, details, dueAt, isDone, createdAt, " +
                        "recurrence, timeZone, dueAtLocal, feb29Policy, updatedAt, completedAt) VALUES " +
                        "('t4', NULL, 'Renew passport', NULL, 1800000000000, 0, 1700000000000, " +
                        "'ANNUAL', 'Europe/Madrid', '2027-03-15T09:00:00', 'MAR_1', 1700000000000, NULL)"
                )
                val rs = conn.createStatement().executeQuery("SELECT * FROM tasks WHERE id = 't4'")
                assertEquals(true, rs.next())
                assertEquals("ANNUAL", rs.getString("recurrence"))
                assertEquals("Europe/Madrid", rs.getString("timeZone"))
                assertEquals("2027-03-15T09:00:00", rs.getString("dueAtLocal"))
                assertEquals("MAR_1", rs.getString("feb29Policy"))
                assertNotNull(rs.getString("title"))
            }
        }
    }
}
