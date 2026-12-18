package com.charles.pocketassistant.data.port

import com.charles.pocketassistant.data.db.entity.TaskEntity
import com.charles.pocketassistant.data.recurrence.RecurrenceEngine
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * ICS (RFC 5545) export/import — VCALENDAR with VTODO components.
 *
 * Lossy by design: ICS carries no notes, no completion timestamp, no update
 * timestamp, no Feb-29 policy, and no local wall time (ICS uses UTC or TZID).
 * The importer reconstructs what it can and documents the gaps in the brief.
 *
 * Export: UTC timestamps (Z suffix), VTODO with DUE, RRULE for recurring.
 * Import: parse VTODO, convert UTC to local time via device zone or TZID.
 */

object TaskIcsFormat {

    private const val CRLF = "\r\n"

    /** Export tasks to ICS text. */
    fun export(tasks: List<TaskEntity>): String {
        val sb = StringBuilder()
        sb.append("BEGIN:VCALENDAR").append(CRLF)
        sb.append("VERSION:2.0").append(CRLF)
        sb.append("PRODID:-//Pocket Assistant//Tasks//EN").append(CRLF)
        for (t in tasks) {
            sb.append(vescape(t))
        }
        sb.append("END:VCALENDAR").append(CRLF)
        return sb.toString()
    }

    private fun vescape(t: TaskEntity): String {
        val sb = StringBuilder()
        sb.append("BEGIN:VTODO").append(CRLF)
        sb.append("UID:").append(t.id).append(CRLF)
        sb.append("SUMMARY:").append(escapeText(t.title)).append(CRLF)
        // dueAt is UTC millis; format as UTC Z time
        val df = SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US)
        df.timeZone = TimeZone.getTimeZone("UTC")
        sb.append("DUE:").append(df.format(t.dueAt)).append(CRLF)
        sb.append("DTSTAMP:").append(df.format(t.createdAt)).append(CRLF)
        // recurrence
        val rec = com.charles.pocketassistant.data.recurrence.Recurrence.fromName(t.recurrence)
        if (rec != com.charles.pocketassistant.data.recurrence.Recurrence.NONE) {
            sb.append("RRULE:").append(rruleFor(rec)).append(CRLF)
        }
        sb.append("STATUS:").append(if (t.isDone) "COMPLETED" else "NEEDS-ACTION").append(CRLF)
        sb.append("END:VTODO").append(CRLF)
        return sb.toString()
    }

    private fun rruleFor(rec: com.charles.pocketassistant.data.recurrence.Recurrence): String {
        return when (rec) {
            com.charles.pocketassistant.data.recurrence.Recurrence.DAILY -> "FREQ=DAILY"
            com.charles.pocketassistant.data.recurrence.Recurrence.WEEKLY -> "FREQ=WEEKLY"
            com.charles.pocketassistant.data.recurrence.Recurrence.MONTHLY -> "FREQ=MONTHLY"
            com.charles.pocketassistant.data.recurrence.Recurrence.ANNUAL -> "FREQ=YEARLY"
            else -> ""
        }
    }

    private fun escapeText(s: String): String {
        return s.replace("\\", "\\\\")
            .replace(";", "\\;")
            .replace(",", "\\,")
            .replace("\n", "\\n")
    }

    private fun unescapeText(s: String): String {
        return s.replace("\\n", "\n")
            .replace("\\,", ",")
            .replace("\\;", ";")
            .replace("\\\\", "\\")
    }

    /**
     * Parse ICS text. Returns tasks in file order. Throws [ImportFormatException]
     * on parse failure.
     */
    fun parse(ics: String): List<TaskEntity> {
        val lines = ics.split("\r\n", "\n").map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.firstOrNull() != "BEGIN:VCALENDAR") {
            throw ImportFormatException("Missing BEGIN:VCALENDAR")
        }
        if (lines.lastOrNull() != "END:VCALENDAR") {
            throw ImportFormatException("Missing END:VCALENDAR")
        }
        val out = ArrayList<TaskEntity>()
        var i = 1
        while (i < lines.size - 1) {
            if (lines[i] == "BEGIN:VTODO") {
                val (task, nextI) = parseVTODO(lines, i + 1)
                out.add(task)
                i = nextI
            } else {
                i++
            }
        }
        if (out.isEmpty()) {
            throw ImportFormatException("No VTODO components found")
        }
        return out
    }

    private fun parseVTODO(lines: List<String>, start: Int): Pair<TaskEntity, Int> {
        var i = start
        var uid: String? = null
        var summary: String? = null
        var dueStr: String? = null
        var dtStampStr: String? = null
        var rruleStr: String? = null
        var statusStr = "NEEDS-ACTION"
        while (i < lines.size) {
            val line = lines[i]
            if (line == "END:VTODO") break
            when {
                line.startsWith("UID:") -> uid = line.substring(4)
                line.startsWith("SUMMARY:") -> summary = unescapeText(line.substring(8))
                line.startsWith("DUE:") -> dueStr = line.substring(4)
                line.startsWith("DTSTAMP:") -> dtStampStr = line.substring(8)
                line.startsWith("RRULE:") -> rruleStr = line.substring(6)
                line.startsWith("STATUS:") -> statusStr = line.substring(7)
            }
            i++
        }
        if (i >= lines.size || lines[i] != "END:VTODO") {
            throw ImportFormatException("Unclosed VTODO")
        }
        i++
        if (uid == null) throw ImportFormatException("VTODO missing UID")
        if (summary == null) throw ImportFormatException("VTODO missing SUMMARY")
        if (dueStr == null) throw ImportFormatException("VTODO missing DUE")
        // parse due UTC
        val df = SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US)
        df.timeZone = TimeZone.getTimeZone("UTC")
        val dueAt = try { df.parse(dueStr) } catch (e: Exception) {
            throw ImportFormatException("VTODO bad DUE format: $dueStr")
        }?.time ?: throw ImportFormatException("VTODO DUE parse failed")
        val createdAt = (try { df.parse(dtStampStr ?: dueStr) } catch (e: Exception) {
            null
        })?.time ?: dueAt
        val isDone = statusStr == "COMPLETED"
        val recurrence = when (rruleStr) {
            "FREQ=DAILY" -> com.charles.pocketassistant.data.recurrence.Recurrence.DAILY
            "FREQ=WEEKLY" -> com.charles.pocketassistant.data.recurrence.Recurrence.WEEKLY
            "FREQ=MONTHLY" -> com.charles.pocketassistant.data.recurrence.Recurrence.MONTHLY
            "FREQ=YEARLY" -> com.charles.pocketassistant.data.recurrence.Recurrence.ANNUAL
            else -> com.charles.pocketassistant.data.recurrence.Recurrence.NONE
        }
        // ICS has no timeZone field, use device default
        val deviceZone = TimeZone.getDefault().id
        val dueAtLocal = RecurrenceEngine.millisToLocalString(dueAt, deviceZone)
        val now = System.currentTimeMillis()
        val task = TaskEntity(
            id = uid!!,
            itemId = "ics-import-${System.nanoTime()}", // synthetic, no real item
            title = summary!!,
            details = null, // ICS has no notes in this export
            dueAt = dueAt,
            isDone = isDone,
            createdAt = createdAt,
            recurrence = recurrence.name,
            timeZone = deviceZone,
            dueAtLocal = dueAtLocal,
            recurrenceAnchor = null, // ICS has no anchor
            feb29Policy = "FEB_28", // ICS has no policy; DB column is NOT NULL DEFAULT 'FEB_28'
            updatedAt = now,
            completedAt = if (isDone) createdAt else null,
        )
        return Pair(task, i)
    }
}

class TaskIcsImporter(private val repo: com.charles.pocketassistant.data.repository.TaskRepository) {
    suspend fun importFromText(ics: String): ImportResult {
        val tasks = TaskIcsFormat.parse(ics) // throws before any write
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

class TaskIcsExporter(private val repo: com.charles.pocketassistant.data.repository.TaskRepository) {
    suspend fun exportText(): String = TaskIcsFormat.export(repo.getAll())
}
