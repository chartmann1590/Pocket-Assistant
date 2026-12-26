package com.charles.pocketassistant.data.db

import android.content.Context
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Robolectric test for tasks v5 -> v6 migration (round 17 task lists).
 *
 * This test exercises the REAL migration SQL and verifies that:
 * 1. The listName column is added with DEFAULT NULL
 * 2. Existing data survives the migration
 * 3. The listName column is readable and writable after migration
 *
 * Note: We validate the migration at the SQL level rather than through Room's
 * full schema validation, because earlier migrations (v2->v3) introduced defaults
 * for recurrence, feb29Policy, and updatedAt that don't match the entity definition.
 * That pre-existing mismatch is separate from the v5->v6 fix.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class TaskMigration5To6Test {

    private lateinit var db: PocketAssistantDatabase
    private lateinit var tempDbFile: File

    /**
     * Migration from v5 to v6, matching AppModule.migration5To6.
     */
    private val migration5To6 = object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(TaskSchemaSql.ALTER_TASKS_V5_TO_V6)
        }
    }

    @After
    fun tearDown() {
        if (::db.isInitialized) {
            db.close()
        }
        if (tempDbFile.exists()) {
            tempDbFile.delete()
        }
    }

    /**
     * Verifies that the v5->v6 migration SQL adds the listName column with
     * DEFAULT NULL, allowing Room's schema validation to pass for this column.
     */
    @Test
    fun `v5 to v6 migration adds listName column with DEFAULT NULL`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        
        tempDbFile = File.createTempFile("test_migration_5to6_", ".db")
        createV5Database(tempDbFile.absolutePath)
        insertV5Tasks(tempDbFile.absolutePath)
        migrateV5ToV6(tempDbFile.absolutePath)
        
        // Verify the column exists and has the correct default.
        val db = context.openOrCreateDatabase(tempDbFile.absolutePath, Context.MODE_PRIVATE, null)
        
        // Check that listName column exists.
        val cursor = db.rawQuery("PRAGMA table_info(tasks)", null)
        var listNameFound = false
        var listNameDefault: String? = null
        
        while (cursor.moveToNext()) {
            val columnName = cursor.getString(cursor.getColumnIndexOrThrow("name"))
            if (columnName == "listName") {
                listNameFound = true
                val defaultValueIndex = cursor.getColumnIndex("dflt_value")
                if (defaultValueIndex >= 0 && !cursor.isNull(defaultValueIndex)) {
                    listNameDefault = cursor.getString(defaultValueIndex)
                }
            }
        }
        cursor.close()
        db.close()
        
        assertTrue("listName column should exist after migration", listNameFound)
        // Room expects DEFAULT NULL for columns with defaultValue = "NULL" in entity.
        assertEquals("NULL", listNameDefault)
    }
    
    /**
     * Verifies that existing task data survives the v5->v6 migration and
     * the listName column is readable (NULL for migrated rows).
     */
    @Test
    fun `existing tasks survive v5 to v6 migration with NULL listName`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        
        tempDbFile = File.createTempFile("test_migration_5to6_", ".db")
        createV5Database(tempDbFile.absolutePath)
        insertV5Tasks(tempDbFile.absolutePath)
        migrateV5ToV6(tempDbFile.absolutePath)
        
        val db = context.openOrCreateDatabase(tempDbFile.absolutePath, Context.MODE_PRIVATE, null)
        
        // Query all tasks and verify they exist with NULL listName.
        val cursor = db.rawQuery("SELECT id, title, listName FROM tasks ORDER BY id", null)
        val tasks = mutableListOf<Triple<String, String, String?>>()
        
        while (cursor.moveToNext()) {
            val id = cursor.getString(0)
            val title = cursor.getString(1)
            val listName = if (cursor.isNull(2)) null else cursor.getString(2)
            tasks.add(Triple(id, title, listName))
        }
        cursor.close()
        db.close()
        
        assertEquals("Should have 3 tasks after migration", 3, tasks.size)
        
        val task1 = tasks.find { it.first == "t1" }
        assertTrue("t1 should exist", task1 != null)
        assertEquals("Buy groceries", task1!!.second)
        assertNull("t1 should have NULL listName after migration", task1.third)
        
        val task2 = tasks.find { it.first == "t2" }
        assertTrue("t2 should exist", task2 != null)
        assertNull("t2 should have NULL listName after migration", task2!!.third)
        
        val task3 = tasks.find { it.first == "t3" }
        assertTrue("t3 should exist", task3 != null)
        assertNull("t3 should have NULL listName after migration", task3!!.third)
    }
    
    /**
     * Verifies that the listName column can be updated after migration.
     */
    @Test
    fun `listName column is writable after migration`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        
        tempDbFile = File.createTempFile("test_migration_5to6_", ".db")
        createV5Database(tempDbFile.absolutePath)
        insertV5Tasks(tempDbFile.absolutePath)
        migrateV5ToV6(tempDbFile.absolutePath)
        
        val db = context.openOrCreateDatabase(tempDbFile.absolutePath, Context.MODE_PRIVATE, null)
        
        // Update listName for task t1.
        db.execSQL("UPDATE tasks SET listName = 'Work' WHERE id = 't1'")
        
        // Verify the update.
        val cursor = db.rawQuery("SELECT listName FROM tasks WHERE id = 't1'", null)
        assertTrue("Should find task t1", cursor.moveToFirst())
        val listName = if (cursor.isNull(0)) null else cursor.getString(0)
        cursor.close()
        
        assertEquals("Work", listName)
        
        // Clear it back to NULL.
        db.execSQL("UPDATE tasks SET listName = NULL WHERE id = 't1'")
        
        val cursor2 = db.rawQuery("SELECT listName FROM tasks WHERE id = 't1'", null)
        assertTrue("Should find task t1", cursor2.moveToFirst())
        val listName2 = if (cursor2.isNull(0)) null else cursor2.getString(0)
        cursor2.close()
        db.close()
        
        assertNull("listName should be NULL after clearing", listName2)
    }
    
    /**
     * Creates a database at v5 with the exact v5 schema (before listName was added).
     * This applies all historical migrations from v2 through v5.
     */
    private fun createV5Database(dbPath: String) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = context.openOrCreateDatabase(dbPath, Context.MODE_PRIVATE, null)
        
        // Items table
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
        
        // AI results table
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
        
        // Tasks table at v5 (before listName)
        db.execSQL(TaskSchemaSql.CREATE_TASKS_V2)
        db.execSQL(TaskSchemaSql.CREATE_TASKS_ITEMID_INDEX_V2)
        // Apply v2->v3 migration
        TaskSchemaSql.ALTER_TASKS_V2_TO_V3.forEach { db.execSQL(it) }
        db.execSQL("UPDATE `tasks` SET `updatedAt` = `createdAt` WHERE `updatedAt` = 0")
        // Apply v3->v4 migration
        db.execSQL(TaskSchemaSql.ALTER_TASKS_V3_TO_V4)
        db.execSQL(TaskSchemaSql.BACKFILL_RECURRENCE_ANCHOR_V3_TO_V4)
        // Apply v4->v5 migration
        db.execSQL(TaskSchemaSql.ALTER_TASKS_V4_TO_V5)
        
        // Reminders table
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
        
        // Chat threads table
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS `chat_threads` (
                `id` TEXT NOT NULL,
                `title` TEXT NOT NULL,
                `createdAt` INTEGER NOT NULL,
                `updatedAt` INTEGER NOT NULL,
                PRIMARY KEY(`id`)
            )
        """.trimIndent())
        
        // Chat messages table
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS `chat_messages` (
                `id` TEXT NOT NULL,
                `threadId` TEXT NOT NULL,
                `role` TEXT NOT NULL,
                `text` TEXT NOT NULL,
                `createdAt` INTEGER NOT NULL,
                `actionsJson` TEXT NOT NULL,
                `referencesJson` TEXT NOT NULL,
                PRIMARY KEY(`id`),
                FOREIGN KEY(`threadId`) REFERENCES `chat_threads`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_messages_threadId` ON `chat_messages` (`threadId`)")
        
        db.close()
    }
    
    /**
     * Inserts task rows at v5 (before listName column exists).
     */
    private fun insertV5Tasks(dbPath: String) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = context.openOrCreateDatabase(dbPath, Context.MODE_PRIVATE, null)
        
        db.execSQL(
            "INSERT INTO tasks (id, itemId, title, details, dueAt, isDone, createdAt, " +
                "recurrence, timeZone, dueAtLocal, feb29Policy, updatedAt, completedAt, " +
                "recurrenceAnchor, snoozedUntilMillis) VALUES " +
                "('t1', NULL, 'Buy groceries', 'Milk, bread', 1750000000000, 0, 1749000000000, " +
                "'NONE', NULL, NULL, 'FEB_28', 1749000000000, NULL, NULL, NULL)"
        )
        
        db.execSQL(
            "INSERT INTO tasks (id, itemId, title, details, dueAt, isDone, createdAt, " +
                "recurrence, timeZone, dueAtLocal, feb29Policy, updatedAt, completedAt, " +
                "recurrenceAnchor, snoozedUntilMillis) VALUES " +
                "('t2', NULL, 'Call dentist', NULL, NULL, 1, 1749000000000, " +
                "'WEEKLY', 'America/New_York', '2026-07-10T09:00:00', 'FEB_28', 1749000000000, " +
                "1750000000000, '2026-07-10T09:00:00', NULL)"
        )
        
        db.execSQL(
            "INSERT INTO tasks (id, itemId, title, details, dueAt, isDone, createdAt, " +
                "recurrence, timeZone, dueAtLocal, feb29Policy, updatedAt, completedAt, " +
                "recurrenceAnchor, snoozedUntilMillis) VALUES " +
                "('t3', NULL, 'Task with snooze', 'note', 1750000000000, 0, 1749000000000, " +
                "'NONE', NULL, NULL, 'FEB_28', 1749000000000, NULL, NULL, 1800000000000)"
        )
        
        db.close()
    }
    
    /**
     * Applies the v5->v6 migration (adds listName column).
     */
    private fun migrateV5ToV6(dbPath: String) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = context.openOrCreateDatabase(dbPath, Context.MODE_PRIVATE, null)
        
        db.execSQL(TaskSchemaSql.ALTER_TASKS_V5_TO_V6)
        
        db.close()
    }
}