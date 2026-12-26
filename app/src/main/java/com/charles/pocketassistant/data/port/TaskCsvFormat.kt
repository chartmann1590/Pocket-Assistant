package com.charles.pocketassistant.data.port

import com.charles.pocketassistant.data.db.entity.TaskEntity
import com.charles.pocketassistant.data.recurrence.Feb29Policy
import com.charles.pocketassistant.data.recurrence.Recurrence
import com.charles.pocketassistant.data.recurrence.RecurrenceEngine
import java.util.Locale
import java.util.TimeZone

/**
 * CSV (RFC 4180) export/import — one row per task, UTF-8.
 *
 * Lossless: all 13 TaskEntity fields are preserved. The importer reconstructs
 * the full task from the CSV, including notes, policy, completedAt, updatedAt.
 *
 * Export: comma-separated, quoted fields with commas/newlines/quotes escaped.
 * Import: character-level RFC 4180 parser that handles multiline quoted fields.
 */

object TaskCsvFormat {

    private const val HEADER = "id,itemId,title,details,dueAtLocal,timeZone,recurrence,recurrenceAnchor,isDone,createdAt,feb29Policy,updatedAt,completedAt,list"
    private const val HEADER_COLUMNS = 14

    // Round-15 13-column header (no list field) — backward compatibility
    private const val MID_HEADER = "id,itemId,title,details,dueAtLocal,timeZone,recurrence,recurrenceAnchor,isDone,createdAt,feb29Policy,updatedAt,completedAt"
    private const val MID_HEADER_COLUMNS = 13

    // Old header for backward compatibility (will be rejected if not exactly 8 columns)
    private const val OLD_HEADER = "id,title,dueAtLocal,timeZone,recurrence,recurrenceAnchor,isDone,createdAt"
    private const val OLD_HEADER_COLUMNS = 8

    /** Export tasks to CSV text. */
    fun export(tasks: List<TaskEntity>): String {
        val sb = StringBuilder()
        sb.append(HEADER).append('\n')
        for (t in tasks) {
            sb.append(csvEscape(t.id)).append(',')
            sb.append(csvEscape(t.itemId)).append(',')
            sb.append(csvEscape(t.title)).append(',')
            sb.append(csvEscape(t.details ?: "")).append(',')
            sb.append(csvEscape(t.dueAtLocal ?: "")).append(',')
            sb.append(csvEscape(t.timeZone ?: "")).append(',')
            sb.append(csvEscape(t.recurrence)).append(',')
            sb.append(csvEscape(t.recurrenceAnchor ?: "")).append(',')
            sb.append(csvEscape(if (t.isDone) "true" else "false")).append(',')
            sb.append(csvEscape(t.createdAt.toString())).append(',')
            sb.append(csvEscape(t.feb29Policy ?: "")).append(',')
            sb.append(csvEscape(t.updatedAt.toString())).append(',')
            sb.append(csvEscape(t.completedAt?.toString() ?: "")).append(',')
            sb.append(csvEscape(t.listName ?: "")).append('\n')
        }
        return sb.toString()
    }

    /**
     * CSV escape per RFC 4180:
     * - If field contains comma, quote, or newline: wrap in quotes
     * - Inside quoted field: escape quotes by doubling them ("")
     * - Newlines inside quoted fields are preserved as-is (CRLF or LF)
     */
    private fun csvEscape(s: String?): String {
        if (s == null) return ""
        return if (s.contains(',') || s.contains('"') || s.contains('\n') || s.contains('\r')) {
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
     *
     * Supports both new 13-column header and old 8-column header (for backward
     * compatibility). The parser is character-level and handles multiline fields:
     * records are advanced by the true end of each record (just past its record
     * terminator), never by physical lines, so a quoted field containing embedded
     * newlines is consumed whole. Row numbers in error messages count RECORDS.
     */
    fun parse(csv: String): List<TaskEntity> {
        if (csv.isBlank()) throw ImportFormatException("Empty CSV")
        
        // Parse header record to determine format. The header is always a single
        // physical line, but use the record end for consistency.
        val header = splitCsvLine(csv, 0)
        val headerLine = csv.substring(0, header.end)
        
        val isOldFormat = headerLine.trim() == OLD_HEADER
        val isMidFormat = headerLine.trim() == MID_HEADER
        val isNewFormat = headerLine.trim() == HEADER

        if (!isOldFormat && !isMidFormat && !isNewFormat) {
            throw ImportFormatException("Bad CSV header (expected: $HEADER, $MID_HEADER, or $OLD_HEADER)")
        }

        val expectedColumns = when {
            isOldFormat -> OLD_HEADER_COLUMNS
            isMidFormat -> MID_HEADER_COLUMNS
            else -> HEADER_COLUMNS
        }
        
        // Parse data records (start after the header record's terminator).
        val out = ArrayList<TaskEntity>()
        var lineIndex = header.end
        var rowIndex = 0
        
        while (lineIndex < csv.length) {
            val record = splitCsvLine(csv, lineIndex)
            val fields = record.fields
            
            // Skip blank lines (a trailing newline, or a blank line between
            // records) — they are not data records and must not be counted.
            if (fields.size == 1 && fields[0].isEmpty()) {
                lineIndex = record.end
                continue
            }
            
            if (fields.size != expectedColumns) {
                throw ImportFormatException("Row #$rowIndex has ${fields.size} fields (expected $expectedColumns)")
            }
            
            // Advance to just past this record's terminator (handles multiline
            // quoted fields; a trailing empty line is skipped as an empty record).
            lineIndex = record.end
            
            val task = when {
                isOldFormat -> parseOldRow(fields, rowIndex)
                isMidFormat -> parseMidRow(fields, rowIndex)
                else -> parseNewRow(fields, rowIndex)
            }
            out.add(task)
            rowIndex++
        }
        
        if (out.isEmpty()) throw ImportFormatException("No data rows")
        return out
    }

    private fun parseOldRow(fields: List<String>, rowIndex: Int): TaskEntity {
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

    private fun parseNewRow(fields: List<String>, rowIndex: Int): TaskEntity {
        val id = csvUnescape(fields[0])
        val itemId = csvUnescape(fields[1])
        val title = csvUnescape(fields[2])
        val details = csvUnescape(fields[3])
        val dueAtLocal = csvUnescape(fields[4])
        val timeZone = csvUnescape(fields[5])
        val recurrenceStr = csvUnescape(fields[6])
        val anchorStr = csvUnescape(fields[7])
        val isDoneStr = csvUnescape(fields[8])
        val createdAtStr = csvUnescape(fields[9])
        val feb29PolicyStr = csvUnescape(fields[10])
        val updatedAtStr = csvUnescape(fields[11])
        val completedAtStr = csvUnescape(fields[12])
        val listName = csvUnescape(fields[13])
        
        // validate
        try { TimeZone.getTimeZone(timeZone) } catch (e: Exception) {
            throw ImportFormatException("Row #$rowIndex bad timeZone \"$timeZone\"")
        }
        val recurrence = try { Recurrence.valueOf(recurrenceStr) } catch (e: IllegalArgumentException) {
            throw ImportFormatException("Row #$rowIndex unknown recurrence \"$recurrenceStr\"")
        }
        val isDone = isDoneStr.lowercase(Locale.US) == "true"
        val createdAt = createdAtStr.toLongOrNull() ?: throw ImportFormatException("Row #$rowIndex bad createdAt")
        val updatedAt = updatedAtStr.toLongOrNull() ?: throw ImportFormatException("Row #$rowIndex bad updatedAt")
        val completedAt = completedAtStr.toLongOrNull()
        val dueAt = RecurrenceEngine.localStringToMillis(dueAtLocal, timeZone)
        
        val feb29Policy = if (feb29PolicyStr.isEmpty()) {
            "FEB_28"
        } else {
            try { Feb29Policy.valueOf(feb29PolicyStr) } catch (e: IllegalArgumentException) {
                throw ImportFormatException("Row #$rowIndex unknown feb29Policy \"$feb29PolicyStr\"")
            }.name
        }
        
        return TaskEntity(
            id = id,
            itemId = itemId,
            title = title,
            details = if (details.isEmpty()) null else details,
            dueAt = dueAt,
            isDone = isDone,
            createdAt = createdAt,
            recurrence = recurrence.name,
            timeZone = timeZone,
            dueAtLocal = dueAtLocal,
            recurrenceAnchor = if (anchorStr.isEmpty()) null else anchorStr,
            feb29Policy = feb29Policy,
            updatedAt = updatedAt,
            completedAt = completedAt,
            listName = if (listName.isEmpty()) null else listName,
        )
    }

    /** Parse a 13-column (Round-15) row — no list field. */
    private fun parseMidRow(fields: List<String>, rowIndex: Int): TaskEntity {
        val id = csvUnescape(fields[0])
        val itemId = csvUnescape(fields[1])
        val title = csvUnescape(fields[2])
        val details = csvUnescape(fields[3])
        val dueAtLocal = csvUnescape(fields[4])
        val timeZone = csvUnescape(fields[5])
        val recurrenceStr = csvUnescape(fields[6])
        val anchorStr = csvUnescape(fields[7])
        val isDoneStr = csvUnescape(fields[8])
        val createdAtStr = csvUnescape(fields[9])
        val feb29PolicyStr = csvUnescape(fields[10])
        val updatedAtStr = csvUnescape(fields[11])
        val completedAtStr = csvUnescape(fields[12])

        // validate
        try { TimeZone.getTimeZone(timeZone) } catch (e: Exception) {
            throw ImportFormatException("Row #$rowIndex bad timeZone \"$timeZone\"")
        }
        val recurrence = try { Recurrence.valueOf(recurrenceStr) } catch (e: IllegalArgumentException) {
            throw ImportFormatException("Row #$rowIndex unknown recurrence \"$recurrenceStr\"")
        }
        val isDone = isDoneStr.lowercase(Locale.US) == "true"
        val createdAt = createdAtStr.toLongOrNull() ?: throw ImportFormatException("Row #$rowIndex bad createdAt")
        val updatedAt = updatedAtStr.toLongOrNull() ?: throw ImportFormatException("Row #$rowIndex bad updatedAt")
        val completedAt = completedAtStr.toLongOrNull()
        val dueAt = RecurrenceEngine.localStringToMillis(dueAtLocal, timeZone)

        val feb29Policy = if (feb29PolicyStr.isEmpty()) {
            "FEB_28"
        } else {
            try { Feb29Policy.valueOf(feb29PolicyStr) } catch (e: IllegalArgumentException) {
                throw ImportFormatException("Row #$rowIndex unknown feb29Policy \"$feb29PolicyStr\"")
            }.name
        }

        return TaskEntity(
            id = id,
            itemId = itemId,
            title = title,
            details = if (details.isEmpty()) null else details,
            dueAt = dueAt,
            isDone = isDone,
            createdAt = createdAt,
            recurrence = recurrence.name,
            timeZone = timeZone,
            dueAtLocal = dueAtLocal,
            recurrenceAnchor = if (anchorStr.isEmpty()) null else anchorStr,
            feb29Policy = feb29Policy,
            updatedAt = updatedAt,
            completedAt = completedAt,
            listName = null,
        )
    }

    /**
     * Find the end of a line (CRLF or LF) starting from position [start].
     * Returns the position of the first character after the line ending.
     */
    private fun findLineEnd(s: String, start: Int): Int {
        var i = start
        while (i < s.length) {
            if (s[i] == '\r' || s[i] == '\n') {
                if (s[i] == '\r' && i + 1 < s.length && s[i + 1] == '\n') {
                    return i + 2
                }
                return i + 1
            }
            i++
        }
        return i
    }

    /**
     * Character-level RFC 4180 CSV parser.
     * Handles:
     * - Quoted fields with commas
     * - Doubled quotes (escaped as "")
     * - Embedded CRLF/LF
     * - Emoji and unicode
     * - Multiline fields
     *
     * @param csv The full CSV string
     * @param start Starting position to parse from
     * @return The fields of ONE full record (with quotes still present for
     *   unescaping later) plus [CsvLineSplit.end]: the index just past the
     *   record's terminator (CRLF or LF), or the end of the string when the
     *   record has no trailing newline.
     */
    private fun splitCsvLine(csv: String, start: Int): CsvLineSplit {
        val out = ArrayList<String>()
        var i = start
        // True when the record's last consumed character was a field separator
        // (comma) at the very end of the string — i.e. the line ends with a
        // trailing comma and no terminator. RFC 4180 still counts the empty
        // field after that comma, so we append it below.
        var trailingComma = false

        while (i < csv.length) {
            val fieldStart = i
            trailingComma = false

            if (csv[i] == '"') {
                // Quoted field - parse until closing quote
                i++
                while (i < csv.length) {
                    if (csv[i] == '"') {
                        if (i + 1 < csv.length && csv[i + 1] == '"') {
                            i += 2 // escaped quote
                        } else {
                            i++ // closing quote
                            break
                        }
                    } else {
                        i++ // regular character (including newlines)
                    }
                }
                out.add(csv.substring(fieldStart, i))

                // After closing quote, expect comma or end of line
                if (i < csv.length && csv[i] == ',') {
                    i++
                    trailingComma = i == csv.length
                } else if (i < csv.length && (csv[i] == '\r' || csv[i] == '\n')) {
                    // End of record: consume the terminator (CRLF or LF)
                    i = findLineEnd(csv, i)
                    break
                }
            } else {
                // Unquoted field - parse until comma or end of line
                while (i < csv.length && csv[i] != ',') {
                    if (csv[i] == '\r' || csv[i] == '\n') {
                        // End of record, stop parsing
                        break
                    }
                    i++
                }
                out.add(csv.substring(fieldStart, i))

                if (i < csv.length && csv[i] == ',') {
                    i++
                    trailingComma = i == csv.length
                } else if (i < csv.length && (csv[i] == '\r' || csv[i] == '\n')) {
                    // End of record: consume the terminator (CRLF or LF)
                    i = findLineEnd(csv, i)
                    break
                }
            }
        }

        // A trailing comma at end-of-string still denotes one final empty field.
        if (trailingComma) {
            out.add("")
        }

        return CsvLineSplit(out, i)
    }

    /** One CSV record: its [fields] (quotes still present) and [end], the index
     *  just past the record's terminator (CRLF or LF), or the end of the string. */
    private data class CsvLineSplit(val fields: List<String>, val end: Int)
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