package com.charles.pocketassistant.data.db

/**
 * Canonical SQL for the `tasks` table, shared between the Room migration in
 * [com.charles.pocketassistant.di.AppModule] and the JVM migration test
 * (app/src/test/.../TaskMigration2To3Test.kt) so app and test can never drift.
 *
 * Version history of `tasks`:
 *  - v1/v2: id, itemId, title, details, dueAt, isDone, createdAt
 *  - v3 (round 1): adds recurrence, timeZone, dueAtLocal, feb29Policy,
 *    updatedAt, completedAt (all ALTER TABLE ADD COLUMN — non-destructive).
 *  - v4 (round 2): adds recurrenceAnchor (ALTER TABLE ADD COLUMN —
 *    non-destructive) + backfill anchor = dueAtLocal for recurring rows.
 *
 * Column defaults in the v3 ALTERs deliberately mirror the Room entity
 * defaults ("NONE", "FEB_28", 0) so rows migrated from v2 behave like
 * freshly-created one-off tasks.
 */
object TaskSchemaSql {

    /** `tasks` table exactly as Room generated it for database version 2. */
    val CREATE_TASKS_V2: String = """
        CREATE TABLE IF NOT EXISTS `tasks` (
            `id` TEXT NOT NULL,
            `itemId` TEXT,
            `title` TEXT NOT NULL,
            `details` TEXT,
            `dueAt` INTEGER,
            `isDone` INTEGER NOT NULL,
            `createdAt` INTEGER NOT NULL,
            PRIMARY KEY(`id`)
        )
    """.trimIndent()

    /** Index Room creates for TaskEntity's Index("itemId"). */
    const val CREATE_TASKS_ITEMID_INDEX_V2: String =
        "CREATE INDEX IF NOT EXISTS `index_tasks_itemId` ON `tasks` (`itemId`)"

    /**
     * The v2 -> v3 migration body: six non-destructive ALTER TABLE ADD COLUMN
     * statements. Order matters only for readability; SQLite applies them
     * independently.
     */
    val ALTER_TASKS_V2_TO_V3: List<String> = listOf(
        "ALTER TABLE `tasks` ADD COLUMN `recurrence` TEXT NOT NULL DEFAULT 'NONE'",
        "ALTER TABLE `tasks` ADD COLUMN `timeZone` TEXT",
        "ALTER TABLE `tasks` ADD COLUMN `dueAtLocal` TEXT",
        "ALTER TABLE `tasks` ADD COLUMN `feb29Policy` TEXT NOT NULL DEFAULT 'FEB_28'",
        "ALTER TABLE `tasks` ADD COLUMN `updatedAt` INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE `tasks` ADD COLUMN `completedAt` INTEGER"
    )

    /**
     * `tasks` table exactly as Room generated it for database version 3
     * (v2 schema + the six v3 columns, in Room's column order). Used only by
     * the v3 -> v4 migration test to build a realistic starting schema.
     */
    val CREATE_TASKS_V3: String = """
        CREATE TABLE IF NOT EXISTS `tasks` (
            `id` TEXT NOT NULL,
            `itemId` TEXT,
            `title` TEXT NOT NULL,
            `details` TEXT,
            `dueAt` INTEGER,
            `isDone` INTEGER NOT NULL,
            `createdAt` INTEGER NOT NULL,
            `recurrence` TEXT NOT NULL,
            `timeZone` TEXT,
            `dueAtLocal` TEXT,
            `feb29Policy` TEXT NOT NULL,
            `updatedAt` INTEGER NOT NULL,
            `completedAt` INTEGER,
            PRIMARY KEY(`id`)
        )
    """.trimIndent()

    /**
     * The v3 -> v4 migration body (round 2): one non-destructive ALTER TABLE
     * ADD COLUMN for the recurrenceAnchor column, mirroring the Room entity
     * (nullable TEXT, no default).
     */
    const val ALTER_TASKS_V3_TO_V4: String =
        "ALTER TABLE `tasks` ADD COLUMN `recurrenceAnchor` TEXT"

    /**
     * Backfill executed right after [ALTER_TASKS_V3_TO_V4]: every row that was
     * recurring at v3 gets its anchor seeded from its dueAtLocal (the only
     * wall-time it had). One-off rows (recurrence = 'NONE') keep NULL — they
     * have no anchor.
     */
    const val BACKFILL_RECURRENCE_ANCHOR_V3_TO_V4: String =
        "UPDATE `tasks` SET `recurrenceAnchor` = `dueAtLocal` WHERE `recurrence` != 'NONE'"

    /**
     * The v4 -> v5 migration body (round 3 alarms): one non-destructive ALTER
     * TABLE ADD COLUMN for the alarm-snooze column. Existing rows keep NULL
     * (= not snoozed), matching the Room entity default.
     */
    const val ALTER_TASKS_V4_TO_V5: String =
        "ALTER TABLE `tasks` ADD COLUMN `snoozedUntilMillis` INTEGER"
    
    /**
     * The v5 -> v6 migration body (round 17 task lists): one non-destructive ALTER
     * TABLE ADD COLUMN for the listName column. Existing rows keep NULL
     * (= no list), matching the Room entity default. The explicit DEFAULT NULL
     * ensures Room's post-migration schema validation passes.
     */
    const val ALTER_TASKS_V5_TO_V6: String =
        "ALTER TABLE `tasks` ADD COLUMN `listName` TEXT DEFAULT NULL"
}
