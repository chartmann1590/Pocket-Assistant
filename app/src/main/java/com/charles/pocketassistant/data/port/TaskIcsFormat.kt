package com.charles.pocketassistant.data.port

import com.charles.pocketassistant.data.db.entity.TaskEntity
import com.charles.pocketassistant.data.recurrence.Feb29Policy
import com.charles.pocketassistant.data.recurrence.Recurrence
import com.charles.pocketassistant.data.recurrence.RecurrenceEngine
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/**
 * Task import/export in iCalendar format (.ics) - RFC 5545.
 *
 * EXPORT writes one VTODO per task carrying EVERY TaskEntity field so a
 * Pocket -> Pocket round-trip is lossless (round-2c, defect 4):
 *  - SUMMARY            -> title
 *  - DESCRIPTION        -> details (escaped per RFC 5545 3.3.11)
 *  - DUE;TZID=<zone>    -> dueAtLocal as a wall time anchored to the task's
 *                          IANA zone; when no zone is stored the time is
 *                          written as a floating local time.
 *  - COMPLETED          -> completion timestamp for done tasks (UTC)
 *  - PRIORITY           -> 1 (informational for other apps)
 *  - STATUS             -> COMPLETED / NEEDS-ACTION
 *  - UID                -> itemId when present, else pocket-task-<id>
 *  - DTSTAMP            -> required by RFC 5545
 *  - X-POCKET-* properties (RECURRENCE, RECURRENCEANCHOR, FEB29POLICY,
 *    CREATEDAT, UPDATEDAT) - Pocket extensions for fields iCalendar has no
 *    standard property for. Other calendar apps IGNORE these (documented in
 *    ImportExportScreen); they only matter for Pocket -> Pocket round-trips.
 *
 * IMPORT accepts:
 *  - our own exports (full fidelity via the X-POCKET-* extensions),
 *  - foreign VTODOs with plain UTC ("Z") due times - converted to the
 *    device zone,
 *  - foreign VTODOs with floating local due times (no Z, no TZID) - kept
 *    as-is in the device zone,
 *  - foreign VTODOs with TZID - resolved against the JVM zone database;
 *    unknown zones fall back to UTC (never a hard failure).
 * Malformed input throws [ImportFormatException] BEFORE any write.
 *
 * Line folding: RFC 5545 3.1 folds content lines at 75 octets with a leading
 * space on continuation lines. The exporter folds; the importer unfolds
 * before splitting, so folded DESCRIPTION values survive.
 */
object TaskIcsFormat {

    private const val EXPORT_HEADER = """BEGIN:VCALENDAR
VERSION:2.0
PRODID:-//Pocket Assistant//Tasks//EN
"""

    /** ICS local date-time format (no zone): "20270315T090000". */
    private val ICS_LOCAL: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")

    /** ICS UTC stamp format: "20270315T090000Z". */
    private val ICS_UTC: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")

    /**
     * Export tasks to iCalendar text. Every field of every task is carried;
     * lines are folded to <= 75 octets per RFC 5545 3.1.
     */
    fun export(tasks: List<TaskEntity>): String {
        val sb = StringBuilder(EXPORT_HEADER)
        for (task in tasks) {
            sb.append("BEGIN:VTODO\n")
            sb.append(folded("UID:", task.itemId ?: "pocket-task-" + task.id))
            sb.append(folded("SUMMARY:", escape(task.title)))
            if (!task.details.isNullOrBlank()) {
                sb.append(folded("DESCRIPTION:", escape(task.details)))
            }
            sb.append(folded("DTSTAMP:", utcStamp(LocalDateTime.now())))
            sb.append(dueLine(task))
            sb.append("PRIORITY:1\n")
            if (task.isDone) {
                sb.append("STATUS:COMPLETED\n")
                val completed = task.completedAt
                    ?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), ZoneId.of("UTC")) }
                    ?: LocalDateTime.now()
                sb.append(folded("COMPLETED:", completed.format(ICS_UTC)))
            } else {
                sb.append("STATUS:NEEDS-ACTION\n")
            }
            sb.append(folded("X-POCKET-RECURRENCE:", task.recurrence))
            task.recurrenceAnchor?.let {
                sb.append(folded("X-POCKET-RECURRENCEANCHOR:", it))
            }
            sb.append(folded("X-POCKET-FEB29POLICY:", task.feb29Policy))
            sb.append(folded("X-POCKET-CREATEDAT:", utcStamp(task.createdAt)))
            sb.append(folded("X-POCKET-UPDATEDAT:", utcStamp(task.updatedAt)))
            task.completedAt?.let {
                if (!task.isDone) {
                    // Completed in the past but re-opened: keep the stamp for
                    // fidelity (round-trip preserves completedAt).
                    val completed = LocalDateTime.ofInstant(
                        Instant.ofEpochMilli(it), ZoneId.of("UTC")
                    )
                    sb.append(folded("X-POCKET-COMPLETEDAT:", completed.format(ICS_UTC)))
                }
            }
            sb.append("END:VTODO\n")
        }
        sb.append("END:VCALENDAR\n")
        return sb.toString()
    }

    /**
     * DUE line. Prefers the wall-time pair (dueAtLocal + timeZone) so the
     * local time survives DST changes; falls back to converting dueAt millis.
     */
    private fun dueLine(task: TaskEntity): String {
        val local = task.dueAtLocal?.let { parseLocalStamp(it) }
            ?: task.dueAt?.let {
                val zone = task.timeZone?.let { z -> runCatching { ZoneId.of(z) }.getOrNull() }
                    ?: ZoneId.systemDefault()
                LocalDateTime.ofInstant(Instant.ofEpochMilli(it), zone)
            }
            ?: return ""
        val zoneName = task.timeZone
        return if (!zoneName.isNullOrBlank()) {
            "DUE;TZID=$zoneName:" + local.format(ICS_LOCAL) + "\n"
        } else {
            // No stored zone: floating local wall time (RFC 5545).
            "DUE:" + local.format(ICS_LOCAL) + "\n"
        }
    }

    /** Fold one content line to <= 75 octets per RFC 5545 3.1. */
    private fun folded(name: String, value: String): String {
        val line = name + value + "\n"
        if (line.toByteArray(Charsets.UTF_8).size <= 75) return line
        val sb = StringBuilder()
        var current = StringBuilder()
        var currentBytes = 0
        for (ch in line) {
            val chBytes = ch.toString().toByteArray(Charsets.UTF_8).size
            if (currentBytes + chBytes > 74 && current.isNotEmpty()) {
                sb.append(current).append("\r\n ")
                current = StringBuilder()
                currentBytes = 0
            }
            current.append(ch)
            currentBytes += chBytes
        }
        if (current.isNotEmpty()) sb.append(current)
        return sb.toString()
    }

    private fun escape(text: String): String = text
        .replace("\\", "\\\\")
        .replace(";", "\\;")
        .replace(",", "\\,")
        .replace("\n", "\\n")

    private fun unescape(text: String): String = text
        .replace("\\n", "\n")
        .replace("\\N", "\n")
        .replace("\\,", ",")
        .replace("\\;", ";")
        .replace("\\\\", "\\")

    /**
     * Unfold RFC 5545 continuation lines: a line starting with a single
     * space (or tab) continues the previous line.
     */
    private fun unfold(ics: String): String {
        val sb = StringBuilder()
        var first = true
        for (raw in ics.split("\n")) {
            val line = raw.trimEnd('\r')
            if ((line.startsWith(" ") || line.startsWith("\t")) && !first) {
                sb.append(line.substring(1))
            } else {
                if (!first) sb.append("\n")
                sb.append(line)
                first = false
            }
        }
        return sb.toString()
    }

    private fun utcStamp(ldt: LocalDateTime): String =
        ldt.atZone(ZoneId.of("UTC")).format(ICS_UTC)

    private fun utcStamp(millis: Long): String =
        LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneId.of("UTC")).format(ICS_UTC)

    /**
     * Parse an .ics file into task entities.
     *
     * @param deviceZone zone applied to tasks whose due time carries no zone
     * @throws ImportFormatException on malformed input (no VCALENDAR, no
     *   VTODO, missing UID, unparsable due time, ...) - thrown BEFORE the
     *   caller writes anything.
     */
    fun parse(ics: String, deviceZone: ZoneId): List<TaskEntity> {
        if (!ics.contains("BEGIN:VCALENDAR")) {
            throw ImportFormatException("Not an iCalendar file (missing BEGIN:VCALENDAR)")
        }
        val content = unfold(ics)
        val blocks = content.split(Regex("(?i)BEGIN:VTODO")).drop(1)
            .map { block ->
                val endIdx = block.indexOf("END:VTODO", ignoreCase = true)
                if (endIdx >= 0) block.substring(0, endIdx) else block
            }
        if (blocks.isEmpty()) {
            throw ImportFormatException("No VTODO components found in the file")
        }
        val nowMillis = System.currentTimeMillis()
        val out = mutableListOf<TaskEntity>()
        for ((index, block) in blocks.withIndex()) {
            val props = parseProperties(block)
            val uid = props["UID"]
                ?: throw ImportFormatException("VTODO #${index + 1} is missing UID")
            val summary = props["SUMMARY"] ?: ""
            val description = props["DESCRIPTION"]?.let(::unescape)

            // Due time: TZID when present, Z when UTC, else floating.
            val dueLocal: LocalDateTime? = props["DUE"]?.let { due ->
                val tzid = props["DUE_TZID"]
                when {
                    due.endsWith("Z") -> {
                        val utc = parseIcsUtc(due)
                            ?: throw ImportFormatException("VTODO '$summary' has an unparsable DUE")
                        utc.atZone(ZoneId.of("UTC"))
                            .withZoneSameInstant(deviceZone).toLocalDateTime()
                    }
                    tzid != null -> {
                        val zone = resolveZone(tzid)
                        parseIcsLocal(due)?.atZone(zone)?.toLocalDateTime()
                            ?: throw ImportFormatException("VTODO '$summary' has an unparsable DUE")
                    }
                    else -> parseIcsLocal(due)
                        ?: throw ImportFormatException("VTODO '$summary' has an unparsable DUE")
                }
            }
            val completed = props["COMPLETED"]?.let { parseUtcStampMillis(it) }
            val isDone = props["STATUS"]?.uppercase() == "COMPLETED" || completed != null

            val recurrence = Recurrence.fromName(props["X-POCKET-RECURRENCE"])
            val feb29Policy = Feb29Policy.fromName(props["X-POCKET-FEB29POLICY"])
            val anchor = props["X-POCKET-RECURRENCEANCHOR"]?.takeIf { it.isNotBlank() }
                ?.let { anchorStr ->
                    // Convert ICS format (20261214T100000) to ISO format (2026-12-14T10:00:00)
                    parseIcsLocal(anchorStr)?.format(
                        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")
                    ) ?: anchorStr
                }
            val createdAt = props["X-POCKET-CREATEDAT"]?.let { parseUtcStampMillis(it) }
                ?: nowMillis
            val updatedAt = props["X-POCKET-UPDATEDAT"]?.let { parseUtcStampMillis(it) }
                ?: createdAt
            val completedAt = props["X-POCKET-COMPLETEDAT"]?.let { parseUtcStampMillis(it) }
                ?: completed

            // itemId: our exports use itemId as UID; foreign VTODOs keep their
            // UID as-is. The DB id stays empty so Room generates a fresh row
            // (empty string PK would collide on repeated imports).
            val itemId = uid

            val dueAt = dueLocal?.atZone(deviceZone)?.toInstant()?.toEpochMilli()

            out.add(
                TaskEntity(
                    id = "",
                    itemId = itemId,
                    title = summary.ifBlank { "Imported task" },
                    details = description,
                    dueAt = dueAt,
                    isDone = isDone,
                    createdAt = createdAt,
                    recurrence = recurrence.name,
                    timeZone = props["DUE_TZID"] ?: deviceZone.id,
                    dueAtLocal = dueLocal?.format(
                        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")
                    ),
                    recurrenceAnchor = anchor,
                    feb29Policy = feb29Policy.name,
                    updatedAt = updatedAt,
                    completedAt = completedAt,
                )
            )
        }
        return out
    }

    /**
     * Parse one VTODO block into a property map. Keys are normalised to
     * uppercase; parameters are kept under "NAME_PARAM" (e.g. "DUE_TZID" for
     * "DUE;TZID=America/New_York:..."). Values are the text after ":".
     */
    private fun parseProperties(block: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        for (raw in block.split("\n")) {
            val line = raw.trimEnd('\r')
            if (line.isBlank() || line.startsWith("BEGIN") || line.startsWith("END")) continue
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val namePart = line.substring(0, colon)
            val value = line.substring(colon + 1)
            val semi = namePart.indexOf(';')
            if (semi > 0) {
                val base = namePart.substring(0, semi).uppercase()
                val params = namePart.substring(semi + 1)
                map[base] = value
                for (param in params.split(";")) {
                    val eq = param.indexOf('=')
                    if (eq > 0) {
                        map["${base}_${param.substring(0, eq).uppercase()}"] =
                            param.substring(eq + 1)
                    }
                }
            } else {
                map[namePart.uppercase()] = value
            }
        }
        return map
    }

    private fun parseIcsLocal(value: String): LocalDateTime? = try {
        LocalDateTime.parse(value.removeSuffix("Z"), ICS_LOCAL)
    } catch (_: DateTimeParseException) {
        try {
            LocalDateTime.parse(value, DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmm"))
        } catch (_: DateTimeParseException) {
            null
        }
    }

    private fun parseIcsUtc(value: String): LocalDateTime? = try {
        LocalDateTime.parse(value, ICS_UTC)
    } catch (_: DateTimeParseException) {
        null
    }

    private fun parseUtcStamp(value: String): LocalDateTime? =
        parseIcsUtc(value) ?: parseIcsLocal(value)

    private fun parseUtcStampMillis(value: String): Long? =
        parseUtcStamp(value)?.atZone(ZoneId.of("UTC"))?.toInstant()?.toEpochMilli()

    private fun parseLocalStamp(value: String): LocalDateTime? = try {
        // Accept both "2027-03-15T09:00:00" and "2027-03-15T09:00".
        if (value.length == 16) LocalDateTime.parse(value + ":00") else LocalDateTime.parse(value)
    } catch (_: DateTimeParseException) {
        null
    }

    /**
     * Resolve a TZID to a ZoneId; unknown zones fall back to UTC so the
     * import never fails on a zone the JVM does not know (documented
     * behaviour, same policy as the CSV importer).
     */
    private fun resolveZone(tzid: String): ZoneId = try {
        ZoneId.of(tzid)
    } catch (_: Exception) {
        ZoneId.of("UTC")
    }
}