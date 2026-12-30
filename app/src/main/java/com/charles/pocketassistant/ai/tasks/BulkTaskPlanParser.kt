package com.charles.pocketassistant.ai.tasks

import kotlinx.serialization.json.Json

/**
 * Round 4: parses raw local-model output into a [BulkTaskPlan].
 *
 * Deliberately separate from AiJsonParser.sanitizeAssistant (which hard-filters
 * to create_task/create_reminder and take(3)): bulk ops have a different shape
 * and must not be silently truncated.
 *
 * Tolerates sloppy output (fenced JSON, trailing prose, missing fields) but
 * validates semantics strictly: an invalid verb, unparseable date, invented
 * index, empty selector, or impossible shift rejects the ENTIRE plan
 * (all-or-nothing). [PlanResult.Invalid] carries an honest user-facing reason.
 */
object BulkTaskPlanParser {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val VALID_VERBS = setOf("create", "complete", "reopen", "reschedule", "edit", "delete", "list")
    private val VALID_NOTES_MODES = setOf("replace", "append")
    private val VALID_RECURRENCES = setOf("annual", "none")
    private val VALID_SELECTORS = setOf("open", "done", "overdue", "today", "this_week", "no_date")
    private val MAX_OPS = 20
    private val MAX_INDICES = 40

    fun parse(raw: String): PlanResult {
        val block = extractJsonBlock(raw.trim()) ?: return PlanResult.Invalid(
            PlanReason.NO_JSON,
            "The model's reply did not contain JSON. Nothing was changed."
        )
        return try {
            val plan = json.decodeFromString(BulkTaskPlan.serializer(), block)
            // Round-4l: the prompt asks for {"ops":[...]}, but small models
            // sometimes answer with a single bare op: {"verb":"complete",
            // "targets":[...]}. Because every BulkTaskPlan field has a default
            // and the JSON parser is configured with ignoreUnknownKeys, that
            // shape decodes SILENTLY into an empty plan (ops=[], reply="")
            // instead of throwing. An empty plan is never a legitimate model
            // answer, so retry as a single BulkOp and wrap it.
            if (plan.ops.isEmpty() && plan.reply.isBlank()) {
                val single = json.decodeFromString(BulkOp.serializer(), block)
                validate(BulkTaskPlan(reply = "", ops = listOf(single)))
            } else {
                validate(plan)
            }
        } catch (e: Exception) {
            // Genuinely malformed JSON (or a bare op that failed even the
            // BulkOp decode): honest failure, never a raw parse error on screen.
            PlanResult.Invalid(
                PlanReason.BAD_JSON,
                "Could not read the model's plan (${e.message?.take(80)}). Nothing was changed."
            )
        }
    }

    /**
     * Round-4l fix: a target whose selector is an index-shaped token ("T1")
     * means the model was pointing at the candidate list the app sent, not a
     * selector kind. Fold those into [Selector.indices] so the executor
     * resolves them against the real candidate rows; keep any title text so
     * the executor can cross-check it (defect: T1 used to fail as
     * "unknown selector" and leaked a Kotlin toString to the user).
     *
     * Round-4p fix: normalize recurrence="none" (case-insensitive) away so it
     * becomes empty/absent BEFORE the executor's mixing check. The 1.5B model
     * pads targets with recurrence="none" as a default; "none" means NO recurrence
     * filter, so it should not count as a filter field when validating mixed-mode targets.
     */
    private fun normalizeTarget(target: Selector): Selector {
        var result = target
        
        // Round-4p: strip recurrence="none" (case-insensitive) so it doesn't trigger
        // the mixing check. Keep genuine recurrence filters ("annual", "any").
        val rec = target.recurrence.trim().lowercase()
        if (rec == "none") {
            result = result.copy(recurrence = "")
        }
        
        val sel = result.selector.trim()
        if (sel.isEmpty() || result.indices.isNotEmpty()) return result
        if (!INDEX_SHAPE.matches(sel)) return result
        // Round-4s: index-authoritative resolution. When an index-shaped selector
        // ("T1") is folded to indices, clear the paired text field so the executor
        // trusts indices only. The model sometimes pairs an index with the wrong
        // title (device 4s failure: T1 paired with "R4Zebra alpha" instead of beta);
        // keeping text caused the executor's intersection check to fail.
        return result.copy(selector = "", indices = listOf(sel.uppercase()), text = "")
    }

    private val INDEX_SHAPE = Regex("^T[1-9][0-9]*$", RegexOption.IGNORE_CASE)

    /**
     * Semantic validation. Returns [PlanResult.Valid] only when EVERY op is
     * well-formed; otherwise [PlanResult.Invalid] with the first problem found.
     */
    fun validate(plan: BulkTaskPlan): PlanResult {
        if (plan.ops.isEmpty()) {
            // Round-4c defect: the prompt tells the model "If nothing matches,
            // say so in 'reply' and return ops: []" — so empty ops with an
            // explanatory reply is a VALID no-match plan (the user gets the
            // model's honest answer), not an error. Empty ops with an empty
            // reply stays invalid (nothing usable at all).
            //
            // Round 5c defect 2: a reply-only plan is NEVER a legitimate answer
            // for a bulk-gated instruction. The model's free-text reply can be a
            // false claim ("Marcando las..." = "marking them...") while ZERO
            // ops are proposed — the user is told the change is happening when
            // nothing was changed. Empty ops always resolve to Invalid(NO_OPS);
            // the UI posts the localized nothing-changed line, never the model
            // text alone. The list-read fallback in the ViewModel still answers
            // genuine list reads from the DB before this path is reached.
            return PlanResult.Invalid(
                PlanReason.NO_OPS,
                "The model proposed no operations. Nothing was changed."
            )
        }
        if (plan.ops.size > MAX_OPS) {
            return PlanResult.Invalid(
                PlanReason.INVALID_PLAN,
                "The plan has ${plan.ops.size} operations; the limit is $MAX_OPS. Nothing was changed."
            )
        }
        // Round-4l: fold index-shaped selectors ("T1") into indices BEFORE
        // validation so they never reach the unknown-selector branch.
        val ops = plan.ops.map { op -> op.copy(targets = op.targets.map(::normalizeTarget)) }
        for ((i, op) in ops.withIndex()) {
            val verb = op.verb.trim().lowercase()
            if (verb !in VALID_VERBS) {
                return PlanResult.Invalid(
                    PlanReason.INVALID_PLAN,
                    "Operation ${i + 1} has unknown verb \"${op.verb}\". Nothing was changed."
                )
            }
            when (verb) {
                "create" -> {
                    if (op.title.isBlank()) {
                        return PlanResult.Invalid(
                            PlanReason.INVALID_PLAN,
                            "Operation ${i + 1} (create) has no title. Nothing was changed."
                        )
                    }
                    if (op.dueAt.isNotBlank() && parseIsoLocal(op.dueAt) == null) {
                        return PlanResult.Invalid(
                            PlanReason.INVALID_PLAN,
                            "Operation ${i + 1} has unparseable dueAt \"${op.dueAt}\". Nothing was changed."
                        )
                    }
                    if (op.recurrence.isNotBlank() && op.recurrence.trim().lowercase() !in VALID_RECURRENCES) {
                        return PlanResult.Invalid(
                            PlanReason.INVALID_PLAN,
                            "Operation ${i + 1} has unknown recurrence \"${op.recurrence}\". Nothing was changed."
                        )
                    }
                }
                "complete", "reopen", "delete" -> {
                    if (op.targets.isEmpty()) {
                        return PlanResult.Invalid(
                            PlanReason.INVALID_PLAN,
                            "Operation ${i + 1} ($verb) has no targets. Nothing was changed."
                        )
                    }
                }
                "list" -> {
                    if (op.targets.isEmpty()) {
                        return PlanResult.Invalid(
                            PlanReason.INVALID_PLAN,
                            "Operation ${i + 1} (list) has no targets. Nothing was changed."
                        )
                    }
                    // list is read-only: no dueAt/shift/change fields allowed (keeps
                    // the verb honest — it can never carry a mutation).
                    if (op.title.isNotBlank() || op.notes.isNotBlank() || op.dueAt.isNotBlank() ||
                        op.shiftDays != null || op.shiftWeeks != null || op.recurrence.isNotBlank()
                    ) {
                        return PlanResult.Invalid(
                            PlanReason.INVALID_PLAN,
                            "Operation ${i + 1} (list) cannot carry changes; use edit/reschedule. Nothing was changed."
                        )
                    }
                }
                "reschedule" -> {
                    if (op.targets.isEmpty()) {
                        return PlanResult.Invalid(
                            PlanReason.INVALID_PLAN,
                            "Operation ${i + 1} (reschedule) has no targets. Nothing was changed."
                        )
                    }
                    val hasDue = op.dueAt.isNotBlank()
                    val hasShift = op.shiftDays != null || op.shiftWeeks != null
                    if (!hasDue && !hasShift) {
                        return PlanResult.Invalid(
                            PlanReason.INVALID_PLAN,
                            "Operation ${i + 1} (reschedule) has neither dueAt nor a shift. Nothing was changed."
                        )
                    }
                    if (hasDue && hasShift) {
                        return PlanResult.Invalid(
                            PlanReason.INVALID_PLAN,
                            "Operation ${i + 1} (reschedule) has both dueAt and a shift; pick one. Nothing was changed."
                        )
                    }
                    if (hasDue && parseIsoLocal(op.dueAt) == null) {
                        return PlanResult.Invalid(
                            PlanReason.INVALID_PLAN,
                            "Operation ${i + 1} has unparseable dueAt \"${op.dueAt}\". Nothing was changed."
                        )
                    }
                    if (op.shiftDays != null && (op.shiftDays == 0 || kotlin.math.abs(op.shiftDays) > 3660)) {
                        return PlanResult.Invalid(
                            PlanReason.INVALID_PLAN,
                            "Operation ${i + 1} shiftDays ${op.shiftDays} is out of range (-3660..3660, non-zero). Nothing was changed."
                        )
                    }
                    if (op.shiftWeeks != null && (op.shiftWeeks == 0 || kotlin.math.abs(op.shiftWeeks) > 520)) {
                        return PlanResult.Invalid(
                            PlanReason.INVALID_PLAN,
                            "Operation ${i + 1} shiftWeeks ${op.shiftWeeks} is out of range (-520..520, non-zero). Nothing was changed."
                        )
                    }
                }
                "edit" -> {
                    if (op.targets.isEmpty()) {
                        return PlanResult.Invalid(
                            PlanReason.INVALID_PLAN,
                            "Operation ${i + 1} (edit) has no targets. Nothing was changed."
                        )
                    }
                    val hasChange = op.title.isNotBlank() || op.notes.isNotBlank() || op.recurrence.isNotBlank()
                    if (!hasChange) {
                        return PlanResult.Invalid(
                            PlanReason.INVALID_PLAN,
                            "Operation ${i + 1} (edit) changes nothing. Nothing was changed."
                        )
                    }
                    if (op.notesMode.trim().lowercase() !in VALID_NOTES_MODES) {
                        return PlanResult.Invalid(
                            PlanReason.INVALID_PLAN,
                            "Operation ${i + 1} has unknown notesMode \"${op.notesMode}\". Nothing was changed."
                        )
                    }
                    if (op.recurrence.isNotBlank() && op.recurrence.trim().lowercase() !in VALID_RECURRENCES) {
                        return PlanResult.Invalid(
                            PlanReason.INVALID_PLAN,
                            "Operation ${i + 1} has unknown recurrence \"${op.recurrence}\". Nothing was changed."
                        )
                    }
                }
            }
            // Target validation (all verbs that use targets).
            if (op.targets.isNotEmpty()) {
                for ((t, target) in op.targets.withIndex()) {
                    val err = validateTarget(target)
                    if (err != null) {
                        return PlanResult.Invalid(
                            PlanReason.INVALID_PLAN,
                            "Operation ${i + 1}, target ${t + 1}: $err Nothing was changed."
                        )
                    }
                }
            }
        }
        return PlanResult.Valid(plan.copy(ops = ops))
    }

    private fun validateTarget(target: Selector): String? {
        val hasIndices = target.indices.any { it.isNotBlank() }
        val hasFields = target.selector.isNotBlank() || target.text.isNotBlank() || target.recurrence.isNotBlank()
        if (!hasIndices && !hasFields) {
            return "empty selector matches nothing."
        }
        if (target.indices.size > MAX_INDICES) {
            return "too many indices (max $MAX_INDICES)."
        }
        for (idx in target.indices) {
            if (!idx.trim().matches(Regex("T[1-9][0-9]*"))) {
                return "index \"$idx\" is not a T-number (T1..T${MAX_INDICES})."
            }
            val n = idx.trim().drop(1).toIntOrNull() ?: return "index \"$idx\" is not a T-number."
            if (n > MAX_INDICES) return "index \"$idx\" is out of range (T1..T$MAX_INDICES)."
        }
        val sel = target.selector.trim().lowercase()
        if (sel.isNotBlank()) {
            if (sel in VALID_SELECTORS) { /* ok */ } else if (sel.contains("..") || sel.length == 10) {
                // explicit date or date window "yyyy-MM-dd" / "yyyy-MM-dd..yyyy-MM-dd"
                val parts = sel.split("..")
                if (parts.size > 2 || parts.any { parseDateOrNull(it.trim()) == null }) {
                    return "selector \"$target.selector\" is not a valid date or date window."
                }
            }
            // Round-4n: when the selector is not a keyword and not a date, and text is blank,
            // treat it as a title fragment (text target). The executor resolves it with the
            // same case+accent-insensitive substring match as an explicit text field.
            // If text is present, the text wins and the fragment is ignored (precedence rule).
            // No error here: a fragment that matches nothing fails honestly at resolution time.
        }
        val rec = target.recurrence.trim().lowercase()
        if (rec.isNotBlank() && rec !in setOf("annual", "any", "none")) {
            return "unknown recurrence filter \"$target.recurrence\"."
        }
        return null
    }

    /** Extracts the first {...} block from raw model output (fences, prose tolerated). */
    private fun extractJsonBlock(raw: String): String? =
        Regex("\\{[\\s\\S]*\\}").find(raw)?.value

    /**
     * True when [value] carries an explicit time (16 or 19 chars), i.e. the model
     * specified a time of day. Date-only (10 chars) means "preserve the task's
     * existing time-of-day" per defect 2.
     */
    fun hasExplicitTime(value: String): Boolean {
        val v = value.trim()
        return v.length == 16 || v.length == 19
    }

    /** Parses "yyyy-MM-dd'T'HH:mm[:ss]" or "yyyy-MM-dd" (time defaults to 09:00). */
    fun parseIsoLocal(value: String): java.time.LocalDateTime? {
        val v = value.trim()
        if (v.isEmpty()) return null
        return runCatching {
            when {
                v.length == 10 -> java.time.LocalDate.parse(v).atTime(9, 0)
                v.length == 16 -> java.time.LocalDateTime.parse(v + ":00")
                else -> java.time.LocalDateTime.parse(v)
            }
        }.getOrNull()
    }

    /**
     * Parses "yyyy-MM-dd" into a LocalDate, returning null on impossible dates
     * (e.g. "2027-02-30") instead of throwing. Used by validateTarget so an
     * impossible date in a selector yields an honest validation error, not a
     * crash (defect 7).
     */
    private fun parseDateOrNull(value: String): java.time.LocalDate? =
        runCatching { java.time.LocalDate.parse(value) }.getOrNull()
}