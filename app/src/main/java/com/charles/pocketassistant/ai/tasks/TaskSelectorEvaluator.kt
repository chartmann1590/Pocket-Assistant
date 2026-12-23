package com.charles.pocketassistant.ai.tasks

import com.charles.pocketassistant.data.db.entity.TaskEntity
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.text.Normalizer

/**
 * Round-4 Part 1: selector evaluation against the app's own task rows.
 *
 * The model NEVER supplies task IDs. It supplies a [Selector] (status / due window /
 * text / recurrence filters) and/or explicit T-indices from the candidate list the app
 * pre-filtered; this object resolves selectors to real [TaskEntity] rows. Anything that
 * cannot be resolved is an honest failure — the plan is not applied (all-or-nothing).
 *
 * Text match is case- and accent-insensitive ("cafe" matches "café", "naive" matches
 * "naïve"). Due windows are evaluated in the TASK's own zone (mixed timezones at
 * Laura's scale). Pure functions: no DB access here, the caller supplies rows.
 */
object TaskSelectorEvaluator {

    private val DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    /**
     * Resolve a selector against [tasks]. Returns matching tasks sorted by id for
     * deterministic ordering. An empty result is valid (zero matches); the applier
     * decides what to do with it (mutations with zero matches abort the whole plan).
     */
    fun resolve(
        selector: Selector,
        tasks: List<TaskEntity>,
        nowMillis: Long,
        defaultZone: String
    ): List<TaskEntity> {
        var result = tasks
        // Round-4n: when text is present, it wins and selector is ignored for matching.
        // Otherwise, selector can be a keyword (open/done/overdue/today/this_week/no_date),
        // a date, or a title fragment (treated as text target).
        val selRaw = selector.selector.trim().lowercase()
        val textRaw = selector.text.trim()
        
        if (textRaw.isNotBlank()) {
            // Text field is present: it wins, selector fragment is ignored.
            val n = normalize(textRaw)
            result = result.filter {
                normalize(it.title).contains(n) ||
                    (it.details?.let { d -> normalize(d).contains(n) } ?: false)
            }
        } else if (selRaw.isNotBlank()) {
            // No text: interpret selector as keyword, date, or title fragment.
            when {
                selRaw == "open" -> result = result.filter { !it.isDone }
                selRaw == "done" -> result = result.filter { it.isDone }
                selRaw in setOf("overdue", "today", "this_week", "no_date") ||
                    selRaw.contains("..") || selRaw.length == 10 -> {
                    // date or date-window selector
                    result = result.filter { matchesDueWindow(it, selRaw, defaultZone, nowMillis) }
                }
                else -> {
                    // Title fragment: treat as text target (case+accent-insensitive substring).
                    val n = normalize(selRaw)
                    result = result.filter {
                        normalize(it.title).contains(n) ||
                            (it.details?.let { d -> normalize(d).contains(n) } ?: false)
                    }
                }
            }
        }
        
        selector.recurrence.trim().lowercase().takeIf { it.isNotBlank() }?.let { rec ->
            result = result.filter {
                when (rec) {
                    "annual" -> it.recurrence.equals("ANNUAL", ignoreCase = true)
                    "any" -> !it.recurrence.isNullOrBlank() && !it.recurrence.equals("NONE", ignoreCase = true)
                    "none" -> it.recurrence.isNullOrBlank() || it.recurrence.equals("NONE", ignoreCase = true)
                    else -> true
                }
            }
        }
        return result.sortedBy { it.id }
    }

    /**
     * Candidate prefilter for fuzzy references: keyword tokens (title+details, accent-
     * insensitive) produce a capped deterministic candidate list (T1..Tn) — the ONLY
     * list shown to the model. An index outside this list is a parse failure at
     * resolution time. Cap is 40.
     */
    fun prefilter(
        tasks: List<TaskEntity>,
        keyword: String?,
        cap: Int = 40
    ): List<TaskEntity> {
        val open = tasks.filter { !it.isDone }
        if (keyword.isNullOrBlank()) return open.take(cap)
        val tokens = normalize(keyword).split(' ').filter { it.isNotBlank() }
        if (tokens.isEmpty()) return open.take(cap)
        return open.map { t ->
            val title = normalize(t.title)
            val details = t.details?.let { normalize(it) } ?: ""
            val hits = tokens.count { title.contains(it) || details.contains(it) }
            t to hits
        }.filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<TaskEntity, Int>> { it.second }.thenBy { it.first.id })
            .map { it.first }
            .take(cap)
    }

    /** Candidate list rendered for the prompt: T1..Tn with title/due/recurrence. */
    fun renderCandidates(candidates: List<TaskEntity>): String =
        candidates.mapIndexed { i, t ->
            val due = t.dueAtLocal ?: "no date"
            val rec = if (t.recurrence.isNullOrBlank() || t.recurrence.equals("NONE", true)) "none" else t.recurrence.lowercase()
            "T${i + 1} | ${t.title} | due $due | recurrence $rec"
        }.joinToString("\n")

    /**
     * Map T-indices (from the candidate list the app offered) to real task rows.
     * An index that is not a valid T-number, or exceeds the offered candidate count,
     * is an error — the model can never invent IDs.
     */
    fun resolveIndices(
        indices: List<String>,
        candidates: List<TaskEntity>
    ): Result<List<TaskEntity>> {
        val resolved = mutableListOf<TaskEntity>()
        for (raw in indices) {
            val idx = raw.trim()
            if (!idx.matches(Regex("T[1-9][0-9]*"))) {
                return Result.failure(IllegalArgumentException("index \"$idx\" is not a T-number"))
            }
            val n = idx.drop(1).toIntOrNull() ?: return Result.failure(IllegalArgumentException("index \"$idx\" is out of range"))
            if (n > candidates.size) {
                return Result.failure(IllegalArgumentException("index \"$idx\" is out of range (only T1..T${candidates.size} were offered)"))
            }
            resolved += candidates[n - 1]
        }
        return Result.success(resolved.distinctBy { it.id }.sortedBy { it.id })
    }

    private fun matchesDueWindow(task: TaskEntity, due: String, defaultZone: String, nowMillis: Long): Boolean {
        val zone = runCatching { ZoneId.of(task.timeZone) }.getOrDefault(runCatching { ZoneId.of(defaultZone) }.getOrDefault(ZoneId.systemDefault()))
        val today = java.time.Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val dueLocal = task.dueAtLocal?.let { parseLocal(it) }
        return when (due) {
            "overdue" -> {
                dueLocal?.toLocalDate()?.isBefore(today) == true && !task.isDone
            }
            "today" -> {
                dueLocal?.toLocalDate() == today
            }
            "this_week" -> {
                dueLocal?.toLocalDate()?.let { d ->
                    val monday = today.with(java.time.DayOfWeek.MONDAY)
                    val sunday = monday.plusDays(6)
                    !d.isBefore(monday) && !d.isAfter(sunday)
                } ?: false
            }
            "no_date" -> task.dueAtLocal.isNullOrBlank()
            else -> {
                // explicit date or window "yyyy-MM-dd" / "yyyy-MM-dd..yyyy-MM-dd"
                dueLocal ?: return false
                val parts = due.split("..")
                when (parts.size) {
                    1 -> {
                        val d = parseDate(parts[0]) ?: return false
                        dueLocal.toLocalDate() == d
                    }
                    2 -> {
                        val from = parseDate(parts[0]) ?: return false
                        val to = parseDate(parts[1]) ?: return false
                        !dueLocal.toLocalDate().isBefore(from) && !dueLocal.toLocalDate().isAfter(to)
                    }
                    else -> false
                }
            }
        }
    }

    private fun parseDate(s: String): LocalDate? = try {
        LocalDate.parse(s.trim(), DATE)
    } catch (_: Exception) {
        null
    }

    private fun parseLocal(s: String): LocalDateTime? = try {
        if (s.contains('T')) LocalDateTime.parse(s) else LocalDate.parse(s).atTime(9, 0)
    } catch (_: Exception) {
        // Defect 10: corrupt dueAtLocal must NOT silently become 2000-01-01;
        // callers treat null as "no date" so the task simply doesn't match.
        null
    }

    /** NFD-normalize, strip combining marks, lowercase: accent-insensitive compare. */
    fun normalize(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD)
            .filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
            .lowercase()
}