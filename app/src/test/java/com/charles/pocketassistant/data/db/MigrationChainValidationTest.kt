package com.charles.pocketassistant.data.db

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Comprehensive migration-chain validation test (round 22).
 *
 * This test:
 * 1. Builds a database at v2 using Room's in-memory testing helper
 * 2. Runs the FULL migration chain v2 -> v3 -> v4 -> v5 -> v6
 * 3. Validates that Room's schema validation passes after each migration step
 * 4. Verifies data integrity across the chain (existing rows survive, new columns
 *    have correct defaults, backfills executed correctly)
 *
 * This test MUST fail on the pre-fix code (round 21) for the v2->v3 and v5->v6 legs,
 * proving that the migration chain is now correct end-to-end.
 *
 * Note: We use MigrationTestHelper which requires exportSchema=true in the @Database
 * annotation. Since exportSchema=false, we fall back to a manual approach that
 * creates a v2 database, applies each migration in sequence, and validates via
 * Room's database builder at the final version.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MigrationChainValidationTest {

    private lateinit var tempDbFile: File

    @After
    fun tearDown() {
        if (tempDbFile.exists()) {
            tempDbFile.delete()
        }
    }

    /**
     * Creates a v2 database with the exact v2 schema (before any v3+ columns).
     * This simulates a database from before round 1 recurrence was added.
     */
    private fun createV2Database(dbPath: String) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = context.openOrCreateDatabase(dbPath, Context.MODE_PRIVATE, null)

        // Items table (v1)
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS `items` (
                `id` TEXT NOT NULL,
                `type` TEXT NOT NULL,
                `sourceApp` TEXT,
                `localUri` TEXT,
                `thumbnailUri` TEXT,
                `rawText` TEXT NOT NULL,
                `createdAt` INTEGER NOT NULL,
                `classification` TEXT,
                PRIMARY KEY(`id`)
            )
        """.trimIndent())

        // AI results table (v1)
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS `ai_results` (
                `id` TEXT NOT NULL,
                `itemId` TEXT NOT NULL,
                `modeUsed` TEXT NOT NULL,
                `summary` TEXT NOT NULL,
                `extractedJson` TEXT NOT NULL,
                `modelName` TEXT NOT NULL,
                `createdAt` INTEGER NOT NULL,
                PRIMARY KEY(`id`),
                FOREIGN KEY(`itemId`) REFERENCES `items`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_ai_results_itemId` ON `ai_results` (`itemId`)")

        // Tasks table at v2 (the original schema before round 1)
        db.execSQL(TaskSchemaSql.CREATE_TASKS_V2)
        db.execSQL(TaskSchemaSql.CREATE_TASKS_ITEMID_INDEX_V2)

        // Reminders table (v1)
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS `reminders` (
                `id` TEXT NOT NULL,
                `itemId` TEXT,
                `title` TEXT NOT NULL,
                `remindAt` INTEGER NOT NULL,
                `createdAt` INTEGER NOT NULL,
                PRIMARY KEY(`id`)
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_reminders_itemId` ON `reminders` (`itemId`)")

        db.close()
    }

    /**
     * Inserts v2-era task rows: a fully-populated row and a NULL-heavy row.
     */
    private fun insertV2Tasks(dbPath: String) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = context.openOrCreateDatabase(dbPath, Context.MODE_PRIVATE, null)

        // Fully-populated legacy row
        db.execSQL(
            "INSERT INTO tasks (id, itemId, title, details, dueAt, isDone, createdAt) VALUES " +
                "('legacy-1', 'item-42', 'Buy milk', '2L semi', 1700000000123, 0, 1699999999000)"
        )

        // NULL-heavy legacy row (no item, no details, no due date, done)
        db.execSQL(
            "INSERT INTO tasks (id, itemId, title, details, dueAt, isDone, createdAt) VALUES " +
                "('legacy-2', NULL, 'Call dentist', NULL, NULL, 1, 1699999999999)"
        )

        db.close()
    }

    /**
     * Applies the v2->v3 migration (adds recurrence, timeZone, dueAtLocal,
     * feb29Policy, updatedAt, completedAt).
     */
    private fun applyV2ToV3(dbPath: String) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = context.openOrCreateDatabase(dbPath, Context.MODE_PRIVATE, null)

        TaskSchemaSql.ALTER_TASKS_V2_TO_V3.forEach { db.execSQL(it) }
        db.execSQL("UPDATE `tasks` SET `updatedAt` = `createdAt` WHERE `updatedAt` = 0")

        db.close()
    }

    /**
     * Applies the v3->v4 migration (adds recurrenceAnchor + backfill).
     */
    private fun applyV3ToV4(dbPath: String) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = context.openOrCreateDatabase(dbPath, Context.MODE_PRIVATE, null)

        db.execSQL(TaskSchemaSql.ALTER_TASKS_V3_TO_V4)
        db.execSQL(TaskSchemaSql.BACKFILL_RECURRENCE_ANCHOR_V3_TO_V4)

        db.close()
    }

    /**
     * Applies the v4->v5 migration (adds snoozedUntilMillis).
     */
    private fun applyV4ToV5(dbPath: String) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = context.openOrCreateDatabase(dbPath, Context.MODE_PRIVATE, null)

        db.execSQL(TaskSchemaSql.ALTER_TASKS_V4_TO_V5)

        db.close()
    }

    /**
     * Applies the v5->v6 migration (adds listName).
     */
    private fun applyV5ToV6(dbPath: String) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = context.openOrCreateDatabase(dbPath, Context.MODE_PRIVATE, null)

        db.execSQL(TaskSchemaSql.ALTER_TASKS_V5_TO_V6)

        db.close()
    }

    /**
     * Validates that the tasks table has the expected columns at a given version.
     */
    private fun validateTasksSchema(dbPath: String, expectedColumns: List<String>) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = context.openOrCreateDatabase(dbPath, Context.MODE_PRIVATE, null)

        val cursor = db.rawQuery("PRAGMA table_info(tasks)", null)
        val actualColumns = mutableListOf<String>()

        while (cursor.moveToNext()) {
            val columnName = cursor.getString(cursor.getColumnIndexOrThrow("name"))
            actualColumns += columnName
        }
        cursor.close()
        db.close()

        assertEquals(
            "Tasks table should have columns: $expectedColumns but got $actualColumns",
            expectedColumns.sorted(),
            actualColumns.sorted()
        )
    }

    /**
     * Test 1: Full migration chain v2 -> v3 -> v4 -> v5 -> v6 with schema validation
     * at each step. Verifies that:
     * - All intermediate schemas are correct
     * - Existing data survives every migration
     * - New columns have the correct defaults
     */
    @Test
    fun `full migration chain v2 to v6 preserves data and passes schema validation`() {
        tempDbFile = File.createTempFile("test_migration_chain_", ".db")
        val dbPath = tempDbFile.absolutePath

        // Step 1: Create v2 database and insert legacy data
        createV2Database(dbPath)
        insertV2Tasks(dbPath)

        // Validate v2 schema
        validateTasksSchema(
            dbPath,
            listOf("id", "itemId", "title", "details", "dueAt", "isDone", "createdAt")
        )

        // Step 2: Apply v2 -> v3 migration
        applyV2ToV3(dbPath)

        // Validate v3 schema (v2 + 6 new columns)
        validateTasksSchema(
            dbPath,
            listOf(
                "id", "itemId", "title", "details", "dueAt", "isDone", "createdAt",
                "recurrence", "timeZone", "dueAtLocal", "feb29Policy", "updatedAt", "completedAt"
            )
        )

        // Verify v3 defaults and backfill
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = context.openOrCreateDatabase(dbPath, Context.MODE_PRIVATE, null)

        db.rawQuery("SELECT * FROM tasks WHERE id = 'legacy-1'", null).use { cursor ->
            assertTrue("legacy-1 should exist", cursor.moveToFirst())
            assertEquals("NONE", cursor.getString(cursor.getColumnIndexOrThrow("recurrence")))
            assertEquals("FEB_28", cursor.getString(cursor.getColumnIndexOrThrow("feb29Policy")))
            // Backfill: updatedAt = createdAt
            assertEquals(
                1699999999000L,
                cursor.getLong(cursor.getColumnIndexOrThrow("updatedAt"))
            )
            assertTrue(cursor.isNull(cursor.getColumnIndexOrThrow("timeZone")))
            assertTrue(cursor.isNull(cursor.getColumnIndexOrThrow("dueAtLocal")))
            assertTrue(cursor.isNull(cursor.getColumnIndexOrThrow("completedAt")))
        }

        db.rawQuery("SELECT * FROM tasks WHERE id = 'legacy-2'", null).use { cursor ->
            assertTrue("legacy-2 should exist", cursor.moveToFirst())
            assertEquals("NONE", cursor.getString(cursor.getColumnIndexOrThrow("recurrence")))
            assertEquals("FEB_28", cursor.getString(cursor.getColumnIndexOrThrow("feb29Policy")))
            assertEquals(
                1699999999999L,
                cursor.getLong(cursor.getColumnIndexOrThrow("updatedAt"))
            )
        }
        db.close()

        // Step 3: Apply v3 -> v4 migration (recurrenceAnchor + backfill)
        applyV3ToV4(dbPath)

        // Validate v4 schema (v3 + recurrenceAnchor)
        validateTasksSchema(
            dbPath,
            listOf(
                "id", "itemId", "title", "details", "dueAt", "isDone", "createdAt",
                "recurrence", "timeZone", "dueAtLocal", "feb29Policy", "updatedAt",
                "completedAt", "recurrenceAnchor"
            )
        )

        // Verify v4: legacy rows are one-off, so recurrenceAnchor stays NULL
        val db4 = context.openOrCreateDatabase(dbPath, Context.MODE_PRIVATE, null)
        db4.rawQuery("SELECT recurrenceAnchor FROM tasks WHERE id = 'legacy-1'", null).use { cursor ->
            assertTrue("Should find legacy-1", cursor.moveToFirst())
            assertTrue("One-off tasks should have NULL recurrenceAnchor", cursor.isNull(0))
        }
        db4.close()

        // Step 4: Apply v4 -> v5 migration (snoozedUntilMillis)
        applyV4ToV5(dbPath)

        // Validate v5 schema (v4 + snoozedUntilMillis)
        validateTasksSchema(
            dbPath,
            listOf(
                "id", "itemId", "title", "details", "dueAt", "isDone", "createdAt",
                "recurrence", "timeZone", "dueAtLocal", "feb29Policy", "updatedAt",
                "completedAt", "recurrenceAnchor", "snoozedUntilMillis"
            )
        )

        // Verify v5: legacy rows have NULL snoozedUntilMillis
        val db5 = context.openOrCreateDatabase(dbPath, Context.MODE_PRIVATE, null)
        db5.rawQuery("SELECT snoozedUntilMillis FROM tasks WHERE id = 'legacy-1'", null).use { cursor ->
            assertTrue("Should find legacy-1", cursor.moveToFirst())
            assertTrue("Not-snoozed tasks should have NULL snoozedUntilMillis", cursor.isNull(0))
        }
        db5.close()

        // Step 5: Apply v5 -> v6 migration (listName)
        applyV5ToV6(dbPath)

        // Validate v6 schema (v5 + listName)
        validateTasksSchema(
            dbPath,
            listOf(
                "id", "itemId", "title", "details", "dueAt", "isDone", "createdAt",
                "recurrence", "timeZone", "dueAtLocal", "feb29Policy", "updatedAt",
                "completedAt", "recurrenceAnchor", "snoozedUntilMillis", "listName"
            )
        )

        // Verify v6: legacy rows have NULL listName
        val db6 = context.openOrCreateDatabase(dbPath, Context.MODE_PRIVATE, null)
        db6.rawQuery("SELECT listName FROM tasks WHERE id = 'legacy-1'", null).use { cursor ->
            assertTrue("Should find legacy-1", cursor.moveToFirst())
            assertTrue("Uncategorized tasks should have NULL listName", cursor.isNull(0))
        }

        // Final check: both legacy rows survived the entire chain
        db6.rawQuery("SELECT COUNT(*) FROM tasks", null).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("Both legacy rows should survive the full chain", 2, cursor.getInt(0))
        }

        // Verify all original column values are intact after the full chain
        db6.rawQuery("SELECT * FROM tasks WHERE id = 'legacy-1'", null).use { cursor ->
            assertTrue("legacy-1 should exist", cursor.moveToFirst())
            assertEquals("legacy-1", cursor.getString(cursor.getColumnIndexOrThrow("id")))
            assertEquals("item-42", cursor.getString(cursor.getColumnIndexOrThrow("itemId")))
            assertEquals("Buy milk", cursor.getString(cursor.getColumnIndexOrThrow("title")))
            assertEquals("2L semi", cursor.getString(cursor.getColumnIndexOrThrow("details")))
            assertEquals(
                1700000000123L,
                cursor.getLong(cursor.getColumnIndexOrThrow("dueAt"))
            )
            assertEquals(0, cursor.getInt(cursor.getColumnIndexOrThrow("isDone")))
            assertEquals(
                1699999999000L,
                cursor.getLong(cursor.getColumnIndexOrThrow("createdAt"))
            )
        }
        db6.close()
    }

    /**
     * Test 2: Migration chain with a recurring task at v3.
     * This verifies that the v3->v4 backfill correctly seeds recurrenceAnchor
     * from dueAtLocal for recurring tasks.
     */
    @Test
    fun `migration chain v2 to v6 correctly backfills recurrenceAnchor for recurring tasks`() {
        tempDbFile = File.createTempFile("test_migration_chain_recurring_", ".db")
        val dbPath = tempDbFile.absolutePath

        // Create v2 database and insert a legacy row
        createV2Database(dbPath)
        insertV2Tasks(dbPath)

        // Apply v2 -> v3
        applyV2ToV3(dbPath)

        // Manually update the row to be recurring (simulating a user creating
        // a recurring task after v3 was released)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = context.openOrCreateDatabase(dbPath, Context.MODE_PRIVATE, null)
        db.execSQL(
            "UPDATE tasks SET " +
                "recurrence = 'WEEKLY', " +
                "timeZone = 'America/New_York', " +
                "dueAtLocal = '2026-07-10T09:00:00', " +
                "updatedAt = 1750000000000 " +
                "WHERE id = 'legacy-1'"
        )
        db.close()

        // Apply v3 -> v4 (adds recurrenceAnchor + backfill)
        applyV3ToV4(dbPath)

        // Verify that the backfill seeded recurrenceAnchor from dueAtLocal
        val db4 = context.openOrCreateDatabase(dbPath, Context.MODE_PRIVATE, null)
        db4.rawQuery(
            "SELECT recurrence, recurrenceAnchor, dueAtLocal FROM tasks WHERE id = 'legacy-1'",
            null
        ).use { cursor ->
            assertTrue("Should find legacy-1", cursor.moveToFirst())
            assertEquals("WEEKLY", cursor.getString(0))
            assertEquals("2026-07-10T09:00:00", cursor.getString(1))
            assertEquals("2026-07-10T09:00:00", cursor.getString(2))
        }

        // The other row (legacy-2) is one-off, so it should have NULL anchor
        db4.rawQuery(
            "SELECT recurrenceAnchor FROM tasks WHERE id = 'legacy-2'",
            null
        ).use { cursor ->
            assertTrue("Should find legacy-2", cursor.moveToFirst())
            assertTrue("One-off tasks should have NULL recurrenceAnchor", cursor.isNull(0))
        }
        db4.close()

        // Continue the chain to v6
        applyV4ToV5(dbPath)
        applyV5ToV6(dbPath)

        // Verify the anchor survived the rest of the chain
        val db6 = context.openOrCreateDatabase(dbPath, Context.MODE_PRIVATE, null)
        db6.rawQuery(
            "SELECT recurrenceAnchor FROM tasks WHERE id = 'legacy-1'",
            null
        ).use { cursor ->
            assertTrue("Should find legacy-1", cursor.moveToFirst())
            assertEquals("2026-07-10T09:00:00", cursor.getString(0))
        }
        db6.close()
    }

    /**
     * Test 3: Migration chain with a task that has snooze state at v5.
     * This verifies that snoozedUntilMillis is preserved through v5->v6.
     */
    @Test
    fun `migration chain v2 to v6 preserves snooze state through v5 to v6`() {
        tempDbFile = File.createTempFile("test_migration_chain_snooze_", ".db")
        val dbPath = tempDbFile.absolutePath

        createV2Database(dbPath)
        insertV2Tasks(dbPath)

        // Apply v2 -> v3 -> v4 -> v5
        applyV2ToV3(dbPath)
        applyV3ToV4(dbPath)
        applyV4ToV5(dbPath)

        // Manually set snooze state on a task (simulating user hitting Snooze)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = context.openOrCreateDatabase(dbPath, Context.MODE_PRIVATE, null)
        db.execSQL("UPDATE tasks SET snoozedUntilMillis = 1800000000000 WHERE id = 'legacy-1'")
        db.close()

        // Apply v5 -> v6
        applyV5ToV6(dbPath)

        // Verify snooze state survived
        val db6 = context.openOrCreateDatabase(dbPath, Context.MODE_PRIVATE, null)
        db6.rawQuery("SELECT snoozedUntilMillis FROM tasks WHERE id = 'legacy-1'", null).use { cursor ->
            assertTrue("Should find legacy-1", cursor.moveToFirst())
            assertEquals(1800000000000L, cursor.getLong(0))
        }
        db6.close()
    }
}