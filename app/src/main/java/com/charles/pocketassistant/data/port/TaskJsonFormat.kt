package com.charles.pocketassistant.data.port

import com.charles.pocketassistant.data.db.entity.TaskEntity
import com.charles.pocketassistant.data.recurrence.Feb29Policy
import com.charles.pocketassistant.data.recurrence.Recurrence
import com.charles.pocketassistant.data.recurrence.RecurrenceEngine
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Import/export port: JSON, ICS, CSV.
 *
 * JSON is the lossless native format (all TaskEntity fields incl. anchor, policy,
 * dueAtLocal, timeZone, completedAt, updatedAt). ICS and CSV are honest-but-lossy
 * interchange formats; the format contract is documented in _progress/round-2b.md.
 *
 * Parsing uses kotlinx.serialization.json (NOT org.json, which is stubbed in
 * plain JVM unit tests). Timestamps are ISO-8601 UTC strings ("...Z") or raw
 * epoch millis. feb29Policy accepts the app enum names plus the legacy
 * "FEB_28_IN_NON_LEAP" alias (semantically identical to FEB_28) and normalizes
 * both to the app enum.
 */

/** Thrown by every importer when input is malformed. Nothing is written on this path. */
class ImportFormatException(message: String) : Exception(message)

/** Result of one import: how many tasks were written, how many replaced existing ids. */
data class ImportResult(val imported: Int, val duplicatesReplaced: Int)

/**
 * Round-2d defect 5: commit outcome. [committed] carries the stored entities
 * with their real ids (re-read after insert), so reminder scheduling keys off
 * the DB state, not the pre-commit drafts. Carries its own imported/replaced
 * counters (a plain data class, not an ImportResult subclass — callers that
 * only need the counts keep using [ImportResult]).
 */
data class CommitOutcome(
    val imported: Int,
    val duplicatesReplaced: Int,
    val committed: List<TaskEntity>,
)

/**
 * Duplicate-id policy for ALL importers: **last write wins, by file order**.
 * Later tasks with the same id replace earlier ones (the DAO insert is REPLACE);
 * no duplicate rows are created. Import is all-or-nothing: the whole file is
 * parsed and validated before any write, so a single malformed record aborts
 * the import with the database unchanged.
 */
object TaskImportCommit {
    suspend fun commit(
        repo: com.charles.pocketassistant.data.repository.TaskRepository,
        tasks: List<TaskEntity>
    ): CommitOutcome {
        // Round-2e defect 1: reject blank ids before they reach the DAO. An
        // empty-string primary key would collapse multiple tasks into one row
        // under REPLACE strategy. This is a safety net; the ICS parser now
        // derives deterministic ids from UIDs.
        require(tasks.none { it.id.isBlank() }) {
            "Import rejected: task with blank id. Each task must have a non-empty primary key."
        }

        // Round-2c defect 5: the whole list goes in through ONE Room
        // transaction (TaskDao.insertAll is @Transaction), so a failure partway
        // through cannot leave a half-written import behind.
        val existing = repo.getAll().map { it.id }.toSet()
        var replaced = 0
        val withIds = tasks.map { t ->
            if (t.id in existing) replaced++
            t
        }
        repo.insertAllTasks(withIds) // atomic, REPLACE strategy
        // Round-2d defect 5: return the committed entities WITH their stored ids
        // (re-read from the DB after insert), so callers schedule reminders off
        // what was actually stored instead of off the pre-commit drafts.
        val committed = repo.getAll().filter { t -> withIds.any { w -> w.id == t.id } }
        return CommitOutcome(tasks.size, replaced, committed)
    }
}

// ---------------------------------------------------------------------------
// JSON (lossless)
// ---------------------------------------------------------------------------

object TaskJsonFormat {

    const val SCHEMA = "pocket-assistant-tasks"
    const val VERSION = 1

    private val json = Json { ignoreUnknownKeys = true; isLenient = false }

    /** Build the JSON string for a list of tasks (export order = input order). */
    fun export(tasks: List<TaskEntity>): String =
        json.encodeToString(JsonObject.serializer(), buildRoot(tasks))

    private fun buildRoot(tasks: List<TaskEntity>): JsonObject = JsonObject(
        mapOf(
            "schema" to JsonPrimitive(SCHEMA),
            "version" to JsonPrimitive(VERSION),
            "exportedAt" to JsonPrimitive(formatTimestamp(System.currentTimeMillis())),
            "taskCount" to JsonPrimitive(tasks.size),
            "tasks" to JsonArray(tasks.map { taskToJson(it) })
        )
    )

    private fun taskToJson(t: TaskEntity): JsonObject = JsonObject(
        buildMap {
            put("id", JsonPrimitive(t.id))
            put("title", JsonPrimitive(t.title))
            t.details?.let { put("details", JsonPrimitive(it)) }
            t.dueAtLocal?.let { put("dueAtLocal", JsonPrimitive(it)) }
            t.timeZone?.let { put("timeZone", JsonPrimitive(it)) }
            put("recurrence", JsonPrimitive(t.recurrence))
            t.recurrenceAnchor?.let { put("recurrenceAnchor", JsonPrimitive(it)) }
            put("feb29Policy", JsonPrimitive(t.feb29Policy))
            put("isDone", JsonPrimitive(t.isDone))
            put("createdAt", JsonPrimitive(formatTimestamp(t.createdAt)))
            t.completedAt?.let { put("completedAt", JsonPrimitive(formatTimestamp(it))) }
            put("updatedAt", JsonPrimitive(formatTimestamp(t.updatedAt)))
            t.itemId?.let { put("itemId", JsonPrimitive(it)) }
            t.listName?.let { put("list", JsonPrimitive(it)) }
        }
    )

    /** ISO-8601 UTC with seconds, e.g. "2026-12-17T12:00:00Z". */
    private fun formatTimestamp(millis: Long): String {
        val df = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        df.timeZone = TimeZone.getTimeZone("UTC")
        return df.format(millis)
    }

    /**
     * Parse a JSON export. Returns tasks in file order. Throws
     * [ImportFormatException] on schema mismatch or per-task parse failure.
     * Accepts both "schema" (this app) and "format" (round-2 test dataset).
     */
    fun parse(text: String): List<TaskEntity> {
        val root = try {
            json.parseToJsonElement(text)
        } catch (e: Exception) {
            throw ImportFormatException("Not valid JSON: ${e.message}")
        }
        val obj = root as? JsonObject
            ?: throw ImportFormatException("Top-level JSON must be an object")
        val schema = (obj["schema"] ?: obj["format"])
            ?.jsonPrimitiveOrNull()?.content
            ?: throw ImportFormatException("Missing \"schema\"/\"format\" (expected \"$SCHEMA\")")
        if (schema != SCHEMA) {
            throw ImportFormatException("Unknown schema \"$schema\" (expected \"$SCHEMA\")")
        }
        val version = obj["version"]?.jsonPrimitiveOrNull()?.content?.toIntOrNull() ?: 0
        if (version > VERSION) {
            throw ImportFormatException("Unsupported version $version (max supported: $VERSION)")
        }
        val arr = obj["tasks"]?.jsonArrayOrNull()
            ?: throw ImportFormatException("Missing \"tasks\" array")
        return arr.mapIndexed { i, el -> taskFromJson(el, i) }
    }

    private fun taskFromJson(el: JsonElement, index: Int): TaskEntity {
        val o = el as? JsonObject
            ?: throw ImportFormatException("Task #$index is not an object")

        val id = o.reqString("id", index)
        val title = o.reqString("title", index)
        val details = o.optString("details")
        val dueAtLocal = o.reqString("dueAtLocal", index)
        val timeZone = o.reqString("timeZone", index)
        // Reject unknown zone ids up front (java.util silently maps them to GMT).
        if (!zoneIdExists(timeZone)) {
            throw ImportFormatException("Task #$index unknown timeZone \"$timeZone\"")
        }
        val recurrence = parseRecurrence(o.reqString("recurrence", index), index)
        val anchor = o.optString("recurrenceAnchor")
        val policy = parseFeb29Policy(o["feb29Policy"], index)
        val isDone = o.reqBoolean("isDone", index)
        val createdAt = o.reqTimestamp("createdAt", index)
        val completedAt = o.optTimestamp("completedAt")
        // updatedAt is optional in import; default to createdAt if missing.
        val updatedAt = o.optTimestamp("updatedAt") ?: createdAt
        // itemId is optional in import; generate a synthetic id if missing.
        val itemId = o.optString("itemId") ?: "import-$index-${System.nanoTime()}"

        val dueAt = RecurrenceEngine.localStringToMillis(dueAtLocal, timeZone)
            ?: throw ImportFormatException("Task #$index dueAtLocal \"$dueAtLocal\" is not a valid date-time")
        return TaskEntity(
            id = id,
            itemId = itemId,
            title = title,
            details = details,
            dueAt = dueAt,
            isDone = isDone,
            createdAt = createdAt,
            recurrence = recurrence.name,
            timeZone = timeZone,
            dueAtLocal = dueAtLocal,
            recurrenceAnchor = anchor,
            feb29Policy = policy,
            updatedAt = updatedAt,
            completedAt = completedAt,
            listName = o.optString("list"),
        )
    }

    // --- field helpers ------------------------------------------------------

    private fun JsonObject.reqString(key: String, index: Int): String =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw ImportFormatException("Task #$index missing or non-string \"$key\"")

    private fun JsonObject.optString(key: String): String? =
        when (val v = this[key]) {
            null, is JsonNull -> null
            is JsonPrimitive -> if (v.isString) v.content else null
            else -> null
        }

    private fun JsonObject.reqBoolean(key: String, index: Int): Boolean =
        (this[key] as? JsonPrimitive)?.content?.toBooleanStrictOrNull()
            ?: throw ImportFormatException("Task #$index \"$key\" must be a boolean")

    private fun JsonObject.reqTimestamp(key: String, index: Int): Long =
        this[key]?.let { parseTimestamp(it) }
            ?: throw ImportFormatException("Task #$index missing \"$key\"")

    private fun JsonObject.optTimestamp(key: String): Long? =
        when (val v = this[key]) {
            null, is JsonNull -> null
            else -> parseTimestamp(v)
        }

    /** Accepts ISO-8601 UTC ("...Z") or epoch millis (number or numeric string). */
    private fun parseTimestamp(el: JsonElement): Long {
        val prim = el as? JsonPrimitive ?: throw ImportFormatException("Timestamp must be a string or number")
        val content = prim.content
        prim.content.toLongOrNull()?.let { return it }
        val df = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        df.timeZone = TimeZone.getTimeZone("UTC")
        df.isLenient = false
        return try {
            df.parse(content)?.time
                ?: throw ImportFormatException("Bad timestamp \"$content\"")
        } catch (e: Exception) {
            throw ImportFormatException("Bad timestamp \"$content\"")
        }
    }

    private fun parseRecurrence(value: String, index: Int): Recurrence =
        try {
            Recurrence.valueOf(value)
        } catch (e: IllegalArgumentException) {
            throw ImportFormatException("Task #$index unknown recurrence \"$value\"")
        }

    /**
     * feb29Policy normalization (documented in the format contract):
     *  - null / missing            -> "FEB_28" (DB column is NOT NULL DEFAULT 'FEB_28')
     *  - "FEB_28_IN_NON_LEAP"     -> "FEB_28" (legacy alias, semantically identical)
     *  - FEB_28 / MAR_1 / SKIP    -> kept as-is
     *  - anything else            -> ImportFormatException
     */
    private fun parseFeb29Policy(el: JsonElement?, index: Int): String {
        if (el == null || el is JsonNull) return Feb29Policy.FEB_28.name
        val value = (el as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw ImportFormatException("Task #$index feb29Policy must be a string or null")
        return when (value) {
            Feb29Policy.FEB_28.name, Feb29Policy.MAR_1.name, Feb29Policy.SKIP.name -> value
            "FEB_28_IN_NON_LEAP" -> Feb29Policy.FEB_28.name // legacy alias from the 222-task dataset
            else -> throw ImportFormatException("Task #$index unknown feb29Policy \"$value\"")
        }
    }

    private fun JsonElement.jsonPrimitiveOrNull(): JsonPrimitive? = this as? JsonPrimitive
    private fun JsonElement.jsonArrayOrNull(): JsonArray? = this as? JsonArray

    private fun zoneIdExists(id: String): Boolean =
        TimeZone.getAvailableIDs().any { it == id }
}

class TaskJsonImporter(private val repo: com.charles.pocketassistant.data.repository.TaskRepository) {
    suspend fun importFromText(json: String): CommitOutcome {
        val tasks = TaskJsonFormat.parse(json) // throws before any write
        return TaskImportCommit.commit(repo, tasks)
    }
}

class TaskJsonExporter(private val repo: com.charles.pocketassistant.data.repository.TaskRepository) {
    suspend fun exportText(): String = TaskJsonFormat.export(repo.getAll())
}