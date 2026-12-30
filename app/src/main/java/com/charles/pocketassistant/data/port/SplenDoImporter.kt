package com.charles.pocketassistant.data.port

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.charles.pocketassistant.data.db.entity.TaskEntity
import com.charles.pocketassistant.data.recurrence.Recurrence
import com.charles.pocketassistant.data.recurrence.RecurrenceEngine

/**
 * Round-17: importer for SplenDO `.tasksbak` files.
 *
 * A `.tasksbak` is a plain SQLite database exported by the SplenDO task app.
 * We read it **read-only** through the standard Android `SQLiteDatabase` API
 * (never copy or modify the file). The `Tasks` table holds the rows; the
 * list name is resolved defensively from any table whose name contains
 * "list" that has an ID + name column pair.
 *
 * Design for testability: all row mapping lives in pure functions
 * ([mapRepeatMode], [mapDueMillis], [resolveListName], [rowToTask]) that
 * never touch the database, so the mapping logic is unit-testable on the
 * JVM; only [importTasks] touches Android APIs.
 *
 * Column mapping (SplenDO schema):
 *  - tID      -> numeric primary key; Pocket id = "splendo:<tID>" (REPLACE-safe)
 *  - tName    -> title (blank titles are skipped, not rejected)
 *  - tDue     -> epoch millis (nullable; null = no due date)
 *  - tHasDueHour -> 0 means date-only: the due wall time is pinned to 09:00
 *                    in the device zone (SplenDO stores date-only tasks as
 *                    midnight-ish stamps we deliberately override).
 *  - tDone    -> isDone (1 = completed)
 *  - tTaskListID -> foreign key into the list table (0/NULL = uncategorized)
 *  - tRepeatMode / tRepeatMultiplier / tRepeatPeriod -> recurrence (see below)
 */
object SplenDoImporter {

    /**
     * Map a SplenDO `tRepeatMode` to a Pocket [Recurrence].
     *
     * 0 -> NONE, 1 -> DAILY, 2 -> WEEKLY, 3 -> MONTHLY, 4 -> MONTHLY,
     * 5 -> ANNUAL. Mode 6 is SplenDO's custom cadence: the actual interval is
     * carried in [tRepeatPeriod] (in days); we derive the closest fixed
     * cadence instead of losing the task:
     *   - period <= 1 day            -> DAILY
     *   - period % 7 == 0            -> WEEKLY
     *   - period >= 365              -> ANNUAL
     *   - otherwise                  -> MONTHLY
     * Unknown modes fall back to NONE (never throws — an odd value from a
     * newer SplenDO build must not abort the import).
     *
     * The custom multiplier (tRepeatMultiplier) has no representation in
     * Pocket's fixed modes and is intentionally ignored.
     */
    fun mapRepeatMode(mode: Int?, periodDays: Int?): Recurrence = when (mode) {
        1 -> Recurrence.DAILY
        2 -> Recurrence.WEEKLY
        3, 4 -> Recurrence.MONTHLY
        5 -> Recurrence.ANNUAL
        6 -> {
            val days = periodDays
            when {
                days == null || days <= 1 -> Recurrence.DAILY
                days % 7 == 0 -> Recurrence.WEEKLY
                days >= 365 -> Recurrence.ANNUAL
                else -> Recurrence.MONTHLY
            }
        }
        else -> Recurrence.NONE // 0, null, or anything unrecognized
    }

    /**
     * Resolve the due instant for a task row.
     *
     * [dueMillis] null/<=0 -> no due date (null).
     * [hasDueHour] true -> the stamp is used as-is (SplenDO stores a real
     * wall time). false (date-only) -> the due wall time is pinned to 09:00
     * local in [zone], because SplenDO's date-only rows carry a midnight-ish
     * stamp that is not a meaningful time; 09:00 is the app-wide default for
     * "due today" imports.
     */
    fun mapDueMillis(dueMillis: Long?, hasDueHour: Boolean, zone: java.time.ZoneId): Long? {
        if (dueMillis == null || dueMillis <= 0L) return null
        if (hasDueHour) return dueMillis
        val date = java.time.Instant.ofEpochMilli(dueMillis).atZone(zone).toLocalDate()
        return date.atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
    }

    /**
     * Resolve a list name for [listId], defensively:
     *  - null/<=0 listId -> null (uncategorized)
     *  - missing/blank name in the table -> null
     *  - [listNameById] null (no list table found) -> null (never throw; a
     *    database without a usable list table still imports its tasks)
     * Otherwise the trimmed name, or null if it is blank.
     */
    fun resolveListName(listId: Long?, listNameById: Map<Long, String>?): String? {
        if (listId == null || listId <= 0L) return null
        val name = listNameById?.get(listId)?.trim()
        return if (name.isNullOrEmpty()) null else name
    }

    /**
     * Turn one Tasks row (read as a map of column -> value) into a
     * [TaskEntity]. Pure: no DB access. Blank titles return null (skipped).
     */
    fun rowToTask(
        row: Map<String, Any?>,
        listNameById: Map<Long, String>?,
        zone: java.time.ZoneId,
        nowMillis: Long
    ): TaskEntity? {
        val title = (row["tName"] as? String)?.trim()
        if (title.isNullOrEmpty()) return null

        val tId = (row["tID"] as? Number)?.toLong()
        val dueMillis = (row["tDue"] as? Number)?.toLong()
        val hasDueHour = (row["tHasDueHour"] as? Number)?.toInt() == 1
        val isDone = (row["tDone"] as? Number)?.toInt() == 1
        val listId = (row["tTaskListID"] as? Number)?.toLong()
        val mode = (row["tRepeatMode"] as? Number)?.toInt()
        val period = (row["tRepeatPeriod"] as? Number)?.toInt()
        val recurrence = mapRepeatMode(mode, period)
        val dueAt = mapDueMillis(dueMillis, hasDueHour, zone)

        // Wall-time strings only for dated tasks, computed in the device zone
        // (SplenDO stamps are device-local).
        val dueAtLocal = dueAt?.let { RecurrenceEngine.millisToLocalString(it, zone.id) }
        // Anchor only for recurring tasks; the first due date is the anchor.
        val anchor = if (recurrence != Recurrence.NONE && dueAtLocal != null) dueAtLocal else null

        return TaskEntity(
            id = if (tId != null) "splendo:$tId" else "splendo:unknown-${title.hashCode()}",
            itemId = null,
            title = title,
            details = null,
            dueAt = dueAt,
            isDone = isDone,
            createdAt = nowMillis,
            recurrence = recurrence.name,
            timeZone = zone.id,
            dueAtLocal = dueAtLocal,
            recurrenceAnchor = anchor,
            feb29Policy = "FEB_28",
            updatedAt = nowMillis,
            completedAt = if (isDone) nowMillis else null,
            listName = resolveListName(listId, listNameById)
        )
    }

    /**
     * Read a `.tasksbak` SQLite file and map its Tasks rows to [TaskEntity]s.
     * Opens the database **read-only** (SQLITE_OPEN_READONLY) so the source
     * file is never modified. Throws [ImportFormatException] when the file is
     * not a SQLite database with a readable `Tasks` table.
     */
    fun importTasks(
        dbFile: java.io.File,
        zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
        nowMillis: Long = System.currentTimeMillis()
    ): List<TaskEntity> {
        if (!dbFile.exists()) throw ImportFormatException("SplenDO file not found: ${dbFile.path}")
        // Magic-number check first: a real .tasksbak starts with "SQLite format 3\0".
        // (Robolectric's SQLiteDatabase happily creates an empty db for garbage input,
        // so verify the header ourselves.)
        // Round-20 PART 0: InputStream.readNBytes(int) requires API 33, but the app
        // targets minSdk 26 — use an API-26-safe manual buffer loop that reads at
        // most 16 bytes (identical header-check behavior).
        val header = ByteArray(16)
        dbFile.inputStream().use { input ->
            var filled = 0
            while (filled < header.size) {
                val read = input.read(header, filled, header.size - filled)
                if (read < 0) break
                filled += read
            }
            if (filled < header.size) {
                header.copyOf(filled)
            } else {
                header
            }
        }
        if (header.size < 16 || String(header, 0, 15) != "SQLite format 3") {
            throw ImportFormatException("Not a readable SQLite .tasksbak file (bad header)")
        }
        val db = try {
            SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY
            )
        } catch (e: Exception) {
            throw ImportFormatException("Not a readable SQLite .tasksbak file: ${e.message}")
        }

        try {
            // Sanity check: the Tasks table must exist and be queryable.
            val taskCols = queryColumns(db, "Tasks")
                ?: throw ImportFormatException("No Tasks table in this .tasksbak file")
            val wanted = setOf("tID", "tName", "tDue", "tHasDueHour", "tDone", "tTaskListID", "tRepeatMode", "tRepeatPeriod")
            if (taskCols.none { it in wanted }) {
                throw ImportFormatException("Tasks table has none of the expected SplenDO columns")
            }

            val listNames = readListNames(db)

            val rows = db.rawQuery(
                "SELECT tID, tName, tDue, tHasDueHour, tDone, tTaskListID, tRepeatMode, tRepeatPeriod FROM Tasks",
                null
            ).use { c -> readRows(c) }

            return rows.mapNotNull { rowToTask(it, listNames, zone, nowMillis) }
        } finally {
            db.close()
        }
    }

    /**
     * Defensively discover the list table: any table whose name contains
     * "list" (case-insensitive) that has both an id-like and a name-like
     * column. Returns null when no such table exists (tasks still import,
     * just uncategorized).
     */
    private fun readListNames(db: SQLiteDatabase): Map<Long, String>? {
        val tables = try {
            db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c ->
                val names = mutableListOf<String>()
                while (c.moveToNext()) names.add(c.getString(0))
                names
            }
        } catch (e: Exception) {
            return null
        }

        for (table in tables) {
            if (!table.contains("list", ignoreCase = true)) continue
            val cols = try {
                queryColumns(db, table) ?: continue
            } catch (e: Exception) {
                continue
            }
            val idCol = cols.firstOrNull { it.equals("lID", true) || it.equals("id", true) || it.endsWith("ID", true) || it.endsWith("Id", true) }
            val nameCol = cols.firstOrNull { it.equals("lName", true) || it.equals("name", true) || it.endsWith("Name", true) }
            if (idCol == null || nameCol == null) continue

            val map = mutableMapOf<Long, String>()
            try {
                db.rawQuery("SELECT \"$idCol\", \"$nameCol\" FROM \"$table\"", null).use { c ->
                    val idIdx = c.getColumnIndex(idCol)
                    val nameIdx = c.getColumnIndex(nameCol)
                    while (c.moveToNext()) {
                        val id = c.getLong(idIdx)
                        val name = if (nameIdx >= 0) c.getString(nameIdx) else null
                        if (!name.isNullOrBlank()) map[id] = name
                    }
                }
            } catch (e: Exception) {
                continue
            }
            if (map.isNotEmpty()) return map
        }
        return null
    }

    /** Column names of [table], or null when the table cannot be read. */
    private fun queryColumns(db: SQLiteDatabase, table: String): List<String>? = try {
        db.rawQuery("PRAGMA table_info(${table})", null).use { c ->
            val nameIdx = c.getColumnIndex("name")
            val names = mutableListOf<String>()
            while (c.moveToNext()) {
                if (nameIdx >= 0) names.add(c.getString(nameIdx))
            }
            names
        }
    } catch (e: Exception) {
        null
    }

    private fun readRows(c: Cursor): List<Map<String, Any?>> {
        val rows = mutableListOf<Map<String, Any?>>()
        val cols = (0 until c.columnCount).map { c.getColumnName(it) }
        while (c.moveToNext()) {
            val row = mutableMapOf<String, Any?>()
            for ((i, name) in cols.withIndex()) {
                row[name] = when (c.getType(i)) {
                    Cursor.FIELD_TYPE_NULL -> null
                    Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                    Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                    else -> c.getString(i)
                }
            }
            rows.add(row)
        }
        return rows
    }
}