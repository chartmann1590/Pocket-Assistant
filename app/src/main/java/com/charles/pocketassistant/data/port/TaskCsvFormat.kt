package com.charles.pocketassistant.data.port

import com.charles.pocketassistant.data.db.entity.TaskEntity
import com.charles.pocketassistant.data.recurrence.Recurrence
import com.charles.pocketassistant.data.recurrence.RecurrenceEngine
import java.util.Locale
import java.util.TimeZone

/**
 * CSV (RFC 4180) export/import — one row per task, UTF-8.
 *
 * Lossy by design: fewer columns than JSON (no updatedAt, no completedAt, no
 * feb29Policy, no itemId). The importer reconstructs what it can and documents
 * the gaps in the brief.
 *
 * Export: comma-separated, quoted fields with commas/newlines/quotes escaped.
 * Import: parse CSV, validate fields, reconstruct TaskEntity.
 */

object TaskCsvFormat {

    private const val HEADER = "id,title,dueAtLocal,timeZone,recurrence,recurrenceAnchor,isDone,createdAt"

    /** Export tasks to CSV text. */
    fun export(tasks: List<TaskEntity>): String {
        val sb = StringBuilder()
        sb.append(HEADER).append('\n')
        for (t in tasks) {
            sb.append(csvEscape(t.id)).append(',')
            sb.append(csvEscape(t.title)).append(',')
            sb.append(csvEscape(t.dueAtLocal ?: "")).append(',')
            sb.append(csvEscape(t.timeZone ?: "")).append(',')
            sb.append(csvEscape(t.recurrence)).append(',')
            sb.append(csvEscape(t.recurrenceAnchor ?: "")).append(',')
            sb.append(csvEscape(if (t.isDone) "true" else "false")).append(',')
            sb.append(csvEscape(t.createdAt.toString())).append('\n')
        }
        return sb.toString()
    }

    private fun csvEscape(s: String): String {
        return if (s.contains(',') || s.contains('"') || s.contains('\n')) {
            "\"" + s.replace("\"", "\"\"") + "\""
        } else {
            s
        }
    }

    private fun csvUnescape(s: String): String {
        return if (s.startsWith("\"") && s.endsWith("\"")) {
            s.substring(1, s.length - 1).replace("\"\"", "\"")
        } else {
            s
        }
    }

    /**
     * Parse CSV text. Returns tasks in file order. Throws [ImportFormatException]
     * on parse failure.
     */
    fun parse(csv: String): List<TaskEntity> {
        val lines = csv.split('\n').filter { it.trim().isNotEmpty() }
        if (lines.isEmpty()) throw ImportFormatException("Empty CSV")
        if (lines[0].trim() != HEADER) {
            throw ImportFormatException("Bad CSV header (expected: $HEADER)")
        }
        val out = ArrayList<TaskEntity>()
        for (i in 1 until lines.size) {
            out.add(parseRow(lines[i], i - 1))
        }
        if (out.isEmpty()) throw ImportFormatException("No data rows")
        return out
    }

    private fun parseRow(line: String, rowIndex: Int): TaskEntity {
        val fields = splitCsvLine(line)
        if (fields.size != 8) {
            throw ImportFormatException("Row #$rowIndex has ${fields.size} fields (expected 8)")
        }
        val id = csvUnescape(fields[0])
        val title = csvUnescape(fields[1])
        val dueAtLocal = csvUnescape(fields[2])
        val timeZone = csvUnescape(fields[3])
        val recurrenceStr = csvUnescape(fields[4])
        val anchorStr = csvUnescape(fields[5])
        val isDoneStr = csvUnescape(fields[6])
        val createdAtStr = csvUnescape(fields[7])
        // validate
        try { TimeZone.getTimeZone(timeZone) } catch (e: Exception) {
            throw ImportFormatException("Row #$rowIndex bad timeZone \"$timeZone\"")
        }
        val recurrence = try { Recurrence.valueOf(recurrenceStr) } catch (e: IllegalArgumentException) {
            throw ImportFormatException("Row #$rowIndex unknown recurrence \"$recurrenceStr\"")
        }
        val isDone = isDoneStr.lowercase(Locale.US) == "true"
        val createdAt = createdAtStr.toLongOrNull() ?: throw ImportFormatException("Row #$rowIndex bad createdAt")
        val dueAt = RecurrenceEngine.localStringToMillis(dueAtLocal, timeZone)
        val now = System.currentTimeMillis()
        return TaskEntity(
            id = id,
            itemId = "csv-import-$rowIndex-${System.nanoTime()}", // synthetic
            title = title,
            details = null, // CSV has no notes column
            dueAt = dueAt,
            isDone = isDone,
            createdAt = createdAt,
            recurrence = recurrence.name,
            timeZone = timeZone,
            dueAtLocal = dueAtLocal,
            recurrenceAnchor = if (anchorStr.isEmpty()) null else anchorStr,
            feb29Policy = "FEB_28", // CSV has no policy column; DB column is NOT NULL DEFAULT 'FEB_28'
            updatedAt = now,
            completedAt = null, // CSV has no completedAt
        )
    }

    private fun splitCsvLine(line: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        while (i < line.length) {
            if (line[i] == '"') {
                // quoted field
                val start = i
                i++
                while (i < line.length) {
                    if (line[i] == '"') {
                        if (i + 1 < line.length && line[i + 1] == '"') {
                            i += 2 // escaped quote
                        } else {
                            i++
                            break
                        }
                    } else {
                        i++
                    }
                }
                out.add(line.substring(start, i))
                if (i < line.length && line[i] == ',') i++
            } else {
                // unquoted field
                val start = i
                while (i < line.length && line[i] != ',') i++
                out.add(line.substring(start, i))
                if (i < line.length && line[i] == ',') i++
            }
        }
        return out
    }
}

class TaskCsvImporter(private val repo: com.charles.pocketassistant.data.repository.TaskRepository) {
    suspend fun importFromText(csv: String): ImportResult {
        val tasks = TaskCsvFormat.parse(csv) // throws before any write
        return commit(tasks)
    }

    private suspend fun commit(tasks: List<TaskEntity>): ImportResult {
        var replaced = 0
        val existing = repo.getAll().map { it.id }.toSet()
        for (t in tasks) {
            if (t.id in existing) replaced++
            repo.addTask(t)
        }
        return ImportResult(tasks.size, replaced)
    }
}

class TaskCsvExporter(private val repo: com.charles.pocketassistant.data.repository.TaskRepository) {
    suspend fun exportText(): String = TaskCsvFormat.export(repo.getAll())
}
