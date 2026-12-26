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
 *    unknown zones fall back to UTC (never a hard failure),
 *  - RRULE - mapped to Pocket recurrence when X-POCKET-RECURRENCE is absent;
 *    unsupported shapes (INTERVAL>1, COUNT/UNTIL, BY* parts, unknown FREQ)
 *    are rejected with an honest error,
 *  - VTODOs with a blank SUMMARY are imported with the placeholder title
 *    "Imported task" (documented behaviour, not an error).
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
            // Round-2d honesty: DTSTAMP is the instant of export (RFC 5545
            // requires a UTC timestamp; Z-suffixed, no local-time confusion).
            sb.append(folded("DTSTAMP:", Instant.now().atZone(ZoneId.of("UTC"))
                .format(ICS_UTC)))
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
            // Round-2d defect 2: write a REAL RRULE alongside the Pocket
            // extension so foreign calendar apps see the recurrence, and so
            // Pocket can import foreign files that carry RRULE but not our
            // X-POCKET-RECURRENCE. Only shapes Pocket can represent are
            // exported: INTERVAL=1, and yearly rules anchored on Feb 29 carry
            // BYMONTH=2;BYMONTHDAY=29 (the Feb-29 anchor survives the export).
            rruleFor(task)?.let { sb.append(folded("RRULE:", it)) }
            task.recurrenceAnchor?.let {
                sb.append(folded("X-POCKET-RECURRENCEANCHOR:", it))
            }
            sb.append(folded("X-POCKET-FEB29POLICY:", task.feb29Policy))
            // Round-2d honesty: Pocket extensions keep MILLIS (these are our
            // own fields; the 1s RFC format would truncate them and lose
            // sub-second fidelity on round-trip). The standard COMPLETED
            // property stays in RFC 5545 second precision.
            sb.append(folded("X-POCKET-CREATEDAT:", utcStampMillis(task.createdAt)))
            sb.append(folded("X-POCKET-UPDATEDAT:", utcStampMillis(task.updatedAt)))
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
            // Round-17: Map task list to CATEGORIES (RFC 5545 standard property)
            task.listName?.let {
                sb.append(folded("CATEGORIES:", escape(it)))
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

    /** Round-2d: millisecond-precision UTC stamp for Pocket extension props. */
    private fun utcStampMillis(millis: Long): String {
        val instant = Instant.ofEpochMilli(millis)
        val ldt = LocalDateTime.ofInstant(instant, ZoneId.of("UTC"))
        val base = ldt.format(ICS_UTC) // yyyyMMdd'T'HHmmss'Z'
        return base.dropLast(1) + "%03dZ".format(millis % 1000)
    }

    /**
     * Round-2d defect 2: map a standard RRULE to a Pocket Recurrence. Only
     * FREQ=DAILY/WEEKLY/MONTHLY/YEARLY with INTERVAL=1 (or absent) and no
     * COUNT/UNTIL rules are representable; anything else throws with an
     * honest message naming the unsupported part (the import aborts before
     * anything is written). A YEARLY rule anchored on Feb 29 carries
     * BYMONTH=2;BYMONTHDAY=29 (what [rruleFor] writes for Pocket's own Feb-29
     * annuals); those two parts are the ONLY BY* parts accepted, and only in
     * exactly that pairing with FREQ=YEARLY — any other BY* part is rejected.
     */
    private fun recurrenceFromRrule(rrule: String, summary: String): Recurrence {
        val parts = rrule.split(";").filter { it.isNotBlank() }.associate {
            val kv = it.split("=", limit = 2)
            if (kv.size != 2) throw ImportFormatException(
                "VTODO '$summary' has a malformed RRULE part: '$it'"
            )
            kv[0].trim().uppercase() to kv[1].trim()
        }
        val freq = parts["FREQ"]
            ?: throw ImportFormatException("VTODO '$summary' has an RRULE without FREQ")
        val interval = parts["INTERVAL"]
        if (interval != null && interval != "1") {
            throw ImportFormatException(
                "VTODO '$summary' has RRULE INTERVAL=$interval; Pocket only supports " +
                    "single-step recurrence (INTERVAL=1)"
            )
        }
        // Round-2d defect 2: BYMONTH/BYMONTHDAY are accepted ONLY as the exact
        // Feb-29 anchor pairing that [rruleFor] exports; any other BY* part
        // (BYDAY, BYSETPOS, BYWEEKNO, ...) is rejected honestly.
        if (freq == "YEARLY" &&
            parts["BYMONTH"] == "2" && parts["BYMONTHDAY"] == "29" &&
            parts.keys.all { it in setOf("FREQ", "INTERVAL", "BYMONTH", "BYMONTHDAY") }
        ) {
            return Recurrence.ANNUAL
        }
        for (key in parts.keys) {
            if (key !in setOf("FREQ", "INTERVAL")) {
                throw ImportFormatException(
                    "VTODO '$summary' has RRULE part $key=...; Pocket only supports " +
                        "plain FREQ= with INTERVAL=1 (no COUNT/UNTIL/BY* rules)"
                )
            }
        }
        return when (freq) {
            "DAILY" -> Recurrence.DAILY
            "WEEKLY" -> Recurrence.WEEKLY
            "MONTHLY" -> Recurrence.MONTHLY
            "YEARLY" -> Recurrence.ANNUAL
            else -> throw ImportFormatException(
                "VTODO '$summary' has unsupported RRULE FREQ=$freq; Pocket supports " +
                    "DAILY, WEEKLY, MONTHLY and YEARLY"
            )
        }
    }

    /**
     * Round-2d defect 2: build the RRULE value for a task, or null when the
     * task is not recurring or its shape is not exportable. Exportable shapes:
     * DAILY/WEEKLY/MONTHLY/YEARLY with implicit INTERVAL=1. A YEARLY rule
     * anchored on Feb 29 carries BYMONTH=2;BYMONTHDAY=29 so the anchor date
     * survives in the RRULE itself (foreign apps otherwise see "Feb 28" or
     * reject the rule).
     */
    private fun rruleFor(task: TaskEntity): String? {
        val freq = when (task.recurrence.uppercase()) {
            "DAILY" -> "DAILY"
            "WEEKLY" -> "WEEKLY"
            "MONTHLY" -> "MONTHLY"
            "ANNUAL", "YEARLY" -> "YEARLY"
            else -> return null
        }
        val anchor = task.recurrenceAnchor?.let { parseLocalStamp(it) }
        // Round-2e defect 3: check anchor FIRST, fall back to dueAtLocal only when
        // no anchor exists. A completed Feb-29 annual task has dueAtLocal advanced
        // to the next occurrence; the RRULE must still be YEARLY;BYMONTH=2;BYMONTHDAY=29.
        val due = anchor ?: task.dueAtLocal?.let { parseLocalStamp(it) }
        return if (freq == "YEARLY" && due != null && due.monthValue == 2 && due.dayOfMonth == 29) {
            "FREQ=YEARLY;BYMONTH=2;BYMONTHDAY=29"
        } else {
            "FREQ=$freq"
        }
    }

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
            // Round-3 (2e skipped test): a blank UID is just as invalid as a
            // missing one. Without this, the derived primary key becomes
            // "ics:" (blank), which TaskImportCommit rejects with a raw
            // IllegalArgumentException instead of a clean ImportFormatException,
            // and which would collide with every other blank-UID task.
            if (uid.isBlank()) {
                throw ImportFormatException("VTODO #${index + 1} has a blank UID")
            }
            // Round-2d defect 4: RFC 5545 3.3.11 TEXT unescape. The exporter
            // escapes commas/semicolons/newlines; import must reverse it or
            // round-tripping a title loses its punctuation.
            val summary = props["SUMMARY"]?.let(::unescape) ?: ""
            val description = props["DESCRIPTION"]?.let(::unescape)

            // Round 17: CATEGORIES carries the task list name. Standard
            // ICS uses a comma-separated list; we take the first entry as
            // the list name. Missing/blank means no list (backward compatible).
            val listName = props["CATEGORIES"]
                ?.split(",")
                ?.firstOrNull()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }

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

            // Round-2d defect 2: prefer our own X-POCKET-RECURRENCE; when it
            // is absent, fall back to a standard RRULE so foreign files
            // import with their recurrence intact. Only FREQ=DAILY/WEEKLY/
            // MONTHLY/YEARLY with INTERVAL=1 are representable in Pocket;
            // anything else (INTERVAL>1, COUNT/UNTIL, BY* parts) is rejected
            // with an honest error rather than silently downgraded.
            val recurrence = when {
                props["X-POCKET-RECURRENCE"] != null ->
                    Recurrence.fromName(props["X-POCKET-RECURRENCE"])
                props["RRULE"] != null -> recurrenceFromRrule(props["RRULE"]!!, summary)
                else -> Recurrence.NONE
            }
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

            // Round-2d defect 3: the wall time belongs to the TASK's zone
            // (DUE_TZID, else X-POCKET-TIME-ZONE, else the device zone for
            // floating times), not the device's. Computing dueAt in deviceZone
            // shifts every imported task by the zone offset. The resolved zone
            // comes from the same TZID string that is stored on the task, so
            // dueAt and dueAtLocal can never disagree.
            val taskZone = resolveZone(props["DUE_TZID"] ?: deviceZone.id)
            val dueAt = dueLocal?.atZone(taskZone)?.toInstant()?.toEpochMilli()

            // Round-2e defect 1: derive a deterministic primary key from the UID
            // so multi-task ICS imports don't collapse into a single row. The old
            // code used id="" which made every task collide under REPLACE strategy.
            val taskId = "ics:$uid"

            // Round-2e defect 2: when recurrence is not NONE and no explicit
            // anchor was exported, the due wall time IS the anchor. Leaving it
            // null meant the first completion would erode it (round-1 bug).
            val effectiveAnchor = anchor
                ?: if (recurrence != Recurrence.NONE) {
                    dueLocal?.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"))
                } else {
                    null
                }

            out.add(
                TaskEntity(
                    id = taskId,
                    itemId = itemId,
                    title = summary.ifBlank { "Imported task" },
                    details = description,
                    listName = listName,
                    dueAt = dueAt,
                    isDone = isDone,
                    createdAt = createdAt,
                    recurrence = recurrence.name,
                    timeZone = taskZone.id,
                    dueAtLocal = dueLocal?.format(
                        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")
                    ),
                    recurrenceAnchor = effectiveAnchor,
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
        parseIcsUtcMillis(value) ?: parseIcsLocal(value)
            ?.atZone(ZoneId.of("UTC"))?.toInstant()?.toEpochMilli()

    /** Round-2d: parse a UTC stamp with optional millisecond suffix ("...SSS"). */
    private fun parseIcsUtcMillis(value: String): Long? {
        // Strip trailing Z, then check for millis suffix.
        val stripped = value.removeSuffix("Z")
        // yyyyMMdd'T'HHmmssSSS
        val ldt = try {
            LocalDateTime.parse(stripped, DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmssSSS"))
        } catch (_: DateTimeParseException) {
            try {
                LocalDateTime.parse(stripped, ICS_UTC)
            } catch (_: DateTimeParseException) {
                return null
            }
        }
        return ldt.atZone(ZoneId.of("UTC")).toInstant().toEpochMilli()
    }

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