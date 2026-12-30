package com.charles.pocketassistant.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Round 23 Part 2 — migration-chain validation gap and the Round 17
 * negative-control test.
 *
 * What was missing in earlier rounds:
 *
 * 1. [MigrationChainValidationTest] validates COLUMN NAMES (via PRAGMA
 *    table_info) and data survival with raw SQL only. It never compares
 *    migration SQL default values against the entity @ColumnInfo defaults.
 *    The Round 17 bug class was exactly this: `ALTER_TASKS_V2_TO_V3` once
 *    declared `listName TEXT NOT NULL DEFAULT ''` while the entity declared
 *    a different default. A default-value regression would have passed every
 *    earlier test because PRAGMA table_info column names do not change.
 *
 * 2. With `@Database(exportSchema = false)` there is no generated schema
 *    JSON, so `MigrationTestHelper` cannot validate any leg and per-leg Room
 *    opening against golden schemas is impossible. This file says that
 *    plainly (see the last test) instead of pretending otherwise. The honest
 *    strongest checks available without exportSchema are:
 *      (a) raw-SQL column/data checks (MigrationChainValidationTest),
 *      (b) SQL-vs-entity default comparison (this file),
 *      (c) functional SQLite insert-omitting-columns checks (this file),
 *      (d) a negative control proving (b) can catch the bug class (this file).
 *
 * 3. The negative-control test ([wrongDefaultMustBeDetectedByMatcher]) feeds
 *    the default-extraction matcher a deliberately wrong default (the exact
 *    Round 17 bug shape) and asserts the allowed-defaults guard REJECTS it.
 *    Without this test, a bug in the matcher itself (e.g. a regex that never
 *    matches) would make the positive tests vacuously pass.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class Round23MigrationDefaultsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    // ---------------------------------------------------------------
    // Default extraction from production SQL
    // ---------------------------------------------------------------

    /**
     * Extracts `DEFAULT <literal>` values keyed by column name from a
     * CREATE TABLE statement. Returns an empty map when no defaults exist.
     * String literals are returned unquoted; numeric and NULL literals as-is.
     * Only CREATE TABLE statements are parsed; ALTER TABLE statements are
     * handled by [defaultsFromAlterTable] (parsing both with one regex would
     * capture the ALTER keyword as a column name).
     */
    private fun defaultsFromCreateTable(sql: String): Map<String, String> {
        val result = mutableMapOf<String, String>()
        if (!Regex("""(?i)CREATE\s+TABLE""").containsMatchIn(sql)) return result
        // Match a column line with a DEFAULT clause, tolerating backticks.
        val columnPattern = Regex(
            """(?m)^\s*`?([a-zA-Z_][a-zA-Z0-9_]*)`?\s+[A-Za-z]+\b[^\n]*?DEFAULT\s+('(?:[^']|'')*'|[^\s,)]+)"""
        )
        for (match in columnPattern.findAll(sql)) {
            val column = match.groupValues[1]
            val rawLiteral = match.groupValues[2]
            val value = if (rawLiteral.startsWith("'")) {
                rawLiteral.removeSurrounding("'").replace("''", "'")
            } else {
                rawLiteral
            }
            result[column] = value
        }
        return result
    }

    /**
     * Extracts `ADD COLUMN ... DEFAULT <literal>` values from ALTER TABLE
     * statements. Returns an empty map when no defaults exist.
     */
    private fun defaultsFromAlterTable(sql: String): Map<String, String> {
        val result = mutableMapOf<String, String>()
        val alterPattern = Regex(
            """(?i)ALTER\s+TABLE\s+`?\w+`?\s+ADD\s+COLUMN\s+`?([a-zA-Z_][a-zA-Z0-9_]*)`?\s+[A-Za-z]+\b[^\n]*?DEFAULT\s+('(?:[^']|'')*'|[^\s,)]+)"""
        )
        for (match in alterPattern.findAll(sql)) {
            val column = match.groupValues[1]
            val rawLiteral = match.groupValues[2]
            val value = if (rawLiteral.startsWith("'")) {
                rawLiteral.removeSurrounding("'").replace("''", "'")
            } else {
                rawLiteral
            }
            result[column] = value
        }
        return result
    }

    /** The known-correct set of (column -> allowed SQL default) pairs, taken
     *  from the TaskEntity @ColumnInfo defaults. Every DEFAULT literal in the
     *  production migration SQL must be in this set. */
    private val allowedDefaults: Map<String, Set<String>> = mapOf(
        "recurrence" to setOf("NONE"),
        "updatedAt" to setOf("0"),
        "feb29Policy" to setOf("FEB_28"),
        "snoozedUntilMillis" to setOf("NULL"),
        "listName" to setOf("NULL"),
    )

    /** Asserts every extracted default is in the allowed set. Throws
     *  AssertionError on any mismatch or unknown column — this is the guard
     *  that would fail the build on a Round 17 regression. */
    private fun assertDefaultsMatchEntityDefaults(defaults: Map<String, String>, sqlLabel: String) {
        for ((column, value) in defaults) {
            val allowed = allowedDefaults[column]
            assertNotNull(
                "[$sqlLabel] Unexpected DEFAULT on column '$column' = '$value': not in the " +
                    "known-correct set. If this is a new column, add its expected default to " +
                    "allowedDefaults in this test.",
                allowed
            )
            assertTrue(
                "[$sqlLabel] Column '$column' has SQL default '$value' which is not in the " +
                    "allowed set $allowed. This is a Round 17 bug class: migration SQL default " +
                    "must match the entity @ColumnInfo default.",
                allowed!!.contains(value)
            )
        }
    }

    // ---------------------------------------------------------------
    // Positive checks: production SQL defaults match entity defaults
    // ---------------------------------------------------------------

    @Test
    fun `v2 to v3 migration recurrence default is NONE matching entity`() {
        // TaskEntity: `val recurrence: String = "NONE"` (Kotlin default, which
        // Room renders as a column default in generated CREATE TABLE). The v2
        // table has no recurrence column; the v3 ALTER adds it with the default.
        val combined = TaskSchemaSql.ALTER_TASKS_V2_TO_V3.joinToString("\n")
        val sqlDefaults = defaultsFromAlterTable(combined)
        assertEquals(
            "v2->v3 recurrence SQL default must be NONE to match TaskEntity.recurrence Kotlin default",
            "NONE",
            sqlDefaults["recurrence"]
        )
    }

    @Test
    fun `v2 to v3 migration defaults match entity defaults for every added column`() {
        // TaskEntity defaults: recurrence "NONE", feb29Policy "FEB_28", updatedAt 0L.
        // ALTER_TASKS_V2_TO_V3 is the List<String> of ADD COLUMN statements used
        // verbatim by AppModule.migration2To3.
        val combined = TaskSchemaSql.ALTER_TASKS_V2_TO_V3.joinToString("\n")
        val sqlDefaults = defaultsFromAlterTable(combined)
        assertEquals("NONE", sqlDefaults["recurrence"])
        assertEquals("FEB_28", sqlDefaults["feb29Policy"])
        assertEquals("0", sqlDefaults["updatedAt"])
        // And the full sweep: no other default may appear.
        assertDefaultsMatchEntityDefaults(sqlDefaults, "ALTER_TASKS_V2_TO_V3")
    }

    @Test
    fun `v5 to v6 migration listName default is NULL matching entity`() {
        // TaskEntity: @ColumnInfo(name = "listName", defaultValue = "NULL")
        val sqlDefaults = defaultsFromAlterTable(TaskSchemaSql.ALTER_TASKS_V5_TO_V6)
        assertEquals(
            "v5->v6 listName SQL default must be NULL to match TaskEntity.listName @ColumnInfo(defaultValue = \"NULL\")",
            "NULL",
            sqlDefaults["listName"]
        )
    }

    @Test
    fun `v4 to v5 migration adds snoozedUntilMillis with no default matching entity`() {
        // TaskEntity: @ColumnInfo(name = "snoozedUntilMillis", defaultValue = "NULL"),
        // nullable. The ADD COLUMN carries no explicit DEFAULT clause, so SQLite
        // assigns NULL — equivalent to the entity default.
        val sqlDefaults = defaultsFromAlterTable(TaskSchemaSql.ALTER_TASKS_V4_TO_V5)
        assertTrue(
            "v4->v5 snoozedUntilMillis must not carry a non-NULL explicit default",
            sqlDefaults["snoozedUntilMillis"] == null || sqlDefaults["snoozedUntilMillis"] == "NULL"
        )
    }

    @Test
    fun `no migration SQL contains an empty-string default - Round 17 bug must not exist`() {
        // The Round 17 bug shape: a NOT NULL column declared with DEFAULT ''
        // (empty string) while the entity declared a different default. Scan
        // every production migration SQL constant for `DEFAULT ''`.
        val allSql = buildList {
            add(TaskSchemaSql.CREATE_TASKS_V2)
            addAll(TaskSchemaSql.ALTER_TASKS_V2_TO_V3)
            add(TaskSchemaSql.CREATE_TASKS_V3)
            add(TaskSchemaSql.ALTER_TASKS_V3_TO_V4)
            add(TaskSchemaSql.ALTER_TASKS_V4_TO_V5)
            add(TaskSchemaSql.ALTER_TASKS_V5_TO_V6)
        }
        val emptyDefaultPattern = Regex("""(?i)DEFAULT\s+''""")
        for (sql in allSql) {
            assertFalse(
                "Round 17 bug class: migration SQL must never declare DEFAULT '' (empty string). Found in: $sql",
                emptyDefaultPattern.containsMatchIn(sql)
            )
        }
    }

    @Test
    fun `all migration SQL default literals match expected entity defaults`() {
        // Comprehensive sweep: every DEFAULT literal in every migration SQL
        // constant must be in the allowed set. This is the assertion that
        // would fail the build on a Round 17 regression.
        val allSql = mapOf(
            "CREATE_TASKS_V2" to listOf(TaskSchemaSql.CREATE_TASKS_V2),
            "ALTER_TASKS_V2_TO_V3" to TaskSchemaSql.ALTER_TASKS_V2_TO_V3,
            "CREATE_TASKS_V3" to listOf(TaskSchemaSql.CREATE_TASKS_V3),
            "ALTER_TASKS_V3_TO_V4" to listOf(TaskSchemaSql.ALTER_TASKS_V3_TO_V4),
            "ALTER_TASKS_V4_TO_V5" to listOf(TaskSchemaSql.ALTER_TASKS_V4_TO_V5),
            "ALTER_TASKS_V5_TO_V6" to listOf(TaskSchemaSql.ALTER_TASKS_V5_TO_V6),
        )
        for ((label, statements) in allSql) {
            for (statement in statements) {
                val createDefaults = defaultsFromCreateTable(statement)
                val alterDefaults = defaultsFromAlterTable(statement)
                assertDefaultsMatchEntityDefaults(createDefaults + alterDefaults, label)
            }
        }
    }

    // ---------------------------------------------------------------
    // Functional check: defaults actually apply in SQLite
    // ---------------------------------------------------------------

    @Test
    fun `sqlite applies v3 ALTER defaults on insert omitting them`() {
        // Functional proof that the SQL defaults are not just text but behave
        // correctly. Note: CREATE_TASKS_V3 (the golden v3 schema used by test
        // setup) declares columns WITHOUT DEFAULT clauses, so the functional
        // check must go through the real migration path: CREATE_TASKS_V2 +
        // ALTER_TASKS_V2_TO_V3 (the statements that carry the defaults).
        val dbFile = File(context.cacheDir, "r23-defaults-functional.db")
        dbFile.delete()
        val db = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            db.execSQL(TaskSchemaSql.CREATE_TASKS_V2)
            TaskSchemaSql.ALTER_TASKS_V2_TO_V3.forEach { db.execSQL(it) }
            // Insert omitting recurrence, feb29Policy, updatedAt (all NOT NULL
            // with defaults via the ALTERs).
            db.execSQL(
                """
                INSERT INTO tasks (id, title, isDone, createdAt)
                VALUES ('t1', 'Test', 0, 1000)
                """.trimIndent()
            )
            db.rawQuery("SELECT recurrence, feb29Policy, updatedAt FROM tasks WHERE id = 't1'", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(
                    "SQLite must apply recurrence DEFAULT 'NONE' when the column is omitted on insert",
                    "NONE",
                    cursor.getString(0)
                )
                assertEquals(
                    "SQLite must apply feb29Policy DEFAULT 'FEB_28' when the column is omitted on insert",
                    "FEB_28",
                    cursor.getString(1)
                )
                assertEquals(
                    "SQLite must apply updatedAt DEFAULT 0 when the column is omitted on insert",
                    0L,
                    cursor.getLong(2)
                )
            }
        } finally {
            db.close()
            dbFile.delete()
        }
    }

    @Test
    fun `sqlite applies v5 to v6 listName NULL default on insert omitting it`() {
        // Build the full v2 -> v6 chain with raw SQL, then insert a row
        // omitting listName and verify SQLite assigns NULL (the Round 17
        // entity default).
        val dbFile = File(context.cacheDir, "r23-defaults-listname.db")
        dbFile.delete()
        val db = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            db.execSQL(TaskSchemaSql.CREATE_TASKS_V2)
            TaskSchemaSql.ALTER_TASKS_V2_TO_V3.forEach { db.execSQL(it) }
            db.execSQL(TaskSchemaSql.ALTER_TASKS_V3_TO_V4)
            db.execSQL(TaskSchemaSql.ALTER_TASKS_V4_TO_V5)
            db.execSQL(TaskSchemaSql.ALTER_TASKS_V5_TO_V6)
            db.execSQL(
                """
                INSERT INTO tasks (id, title, isDone, createdAt, recurrence, feb29Policy, updatedAt)
                VALUES ('t1', 'Test', 0, 1000, 'NONE', 'FEB_28', 0)
                """.trimIndent()
            )
            db.rawQuery("SELECT listName FROM tasks WHERE id = 't1'", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertTrue(
                    "SQLite must assign NULL to listName when the column is omitted on insert " +
                        "(Round 17 entity default)",
                    cursor.isNull(0)
                )
            }
        } finally {
            db.close()
            dbFile.delete()
        }
    }

    // ---------------------------------------------------------------
    // Negative control: the matcher MUST reject the Round 17 bug shape
    // ---------------------------------------------------------------

    @Test
    fun `wrongDefaultMustBeDetectedByMatcher`() {
        // NEGATIVE CONTROL: feed the default-extraction matcher a deliberately
        // wrong SQL statement containing the exact Round 17 bug shape (a NOT
        // NULL column with DEFAULT '' or a wrong literal) and assert the
        // allowed-defaults guard REJECTS every wrong value. Without this test,
        // a bug in the matcher itself (e.g. a regex that never matches) would
        // make the positive tests vacuously pass.
        val buggySql = """
            CREATE TABLE tasks (
                `id` TEXT NOT NULL,
                `recurrence` TEXT NOT NULL DEFAULT '',
                `feb29Policy` TEXT NOT NULL DEFAULT 'FEB_29',
                `updatedAt` INTEGER NOT NULL DEFAULT 99
            )
        """.trimIndent()
        val defaults = defaultsFromCreateTable(buggySql)
        // The matcher must extract the wrong defaults (proving it reads SQL).
        assertEquals("", defaults["recurrence"])
        assertEquals("FEB_29", defaults["feb29Policy"])
        assertEquals("99", defaults["updatedAt"])
        // And the allowed-defaults guard must REJECT them (proving the guard works).
        var rejectedCount = 0
        for ((column, value) in defaults) {
            val allowed = allowedDefaults[column]
            if (allowed != null) {
                assertFalse(
                    "Negative control failed: the allowed-defaults guard accepted wrong value " +
                        "'$value' for column '$column'. The matcher cannot catch the Round 17 bug class.",
                    allowed.contains(value)
                )
                rejectedCount++
            }
        }
        assertEquals(
            "Negative control failed: expected all 3 wrong defaults to be rejected by the guard",
            3,
            rejectedCount
        )
    }

    // ---------------------------------------------------------------
    // exportSchema=false limitation, stated plainly
    // ---------------------------------------------------------------

    @Test
    fun `exportSchema is false so MigrationTestHelper and per-leg Room validation are unavailable`() {
        // This test documents the limitation rather than testing behaviour:
        // PocketAssistantDatabase declares @Database(exportSchema = false), so
        // no schema JSON files are generated. Consequences:
        //   - androidx.sqlite:testing MigrationTestHelper cannot be used (it
        //     requires schema files to validate each version).
        //   - Per-leg Room.databaseBuilder + validateMigration cannot compare
        //     against golden schemas (none exist).
        // The honest strongest checks available are (a)-(d) listed in the file
        // header. If exportSchema were ever set to true, this test should be
        // replaced with a real MigrationTestHelper chain test.
        //
        // Note: androidx.room.Database has BINARY retention, so the annotation
        // cannot be read via reflection. The verifiable runtime consequence of
        // exportSchema=false is that Room writes no schema JSON: the standard
        // output directory <module>/schemas/ must not exist. Robolectric runs
        // unit tests with the module directory as the working directory; check
        // both the module dir and the repo root to be safe.
        for (candidate in listOf("schemas", "app/schemas")) {
            val schemasDir = File(candidate)
            assertFalse(
                "No exported Room schemas must exist while exportSchema=false. " +
                    "If $candidate/ now exists, exportSchema was enabled — replace this test " +
                    "with a MigrationTestHelper chain test.",
                schemasDir.exists()
            )
        }
    }
}