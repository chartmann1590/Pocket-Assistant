package com.charles.pocketassistant.ai.tasks

import com.charles.pocketassistant.data.db.entity.TaskEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Round-4 Part 1: the bulk task-op executor.
 *
 * Flow (never auto-executes):
 *  1. [preview] resolves a [BulkTaskPlan] against the CURRENT task rows and produces a
 *     [ResolvedPlan]: real titles, before→after values, counts. No writes happen here.
 *  2. The user confirms or cancels in the assistant UI.
 *  3. [apply] (in BulkTaskApplier, DB side) executes the resolved plan transactionally
 *     and produces an [UndoSnapshot].
 *  4. Undo restores the snapshot exactly (full prior rows for edit/delete/complete,
 *     ids for created) and re-syncs alarms.
 *
 * This file is pure: it takes rows, returns plans. It never touches the DB directly —
 * all mutations go through TaskRepository/ItemRepository paths so invariants (anchor
 * healing, alarm re-sync) hold.
 */
object BulkTaskExecutor {

    /**
     * Round-4r + Round-22: Quantifier types for text-target resolution.
     *
     * - ALL: instruction says "all X" → expand to all matching candidates (4q safeguard)
     * - SINGULAR: instruction says "first", "one X", "the X" (non-numeric) → resolve to first match only
     * - AMBIGUOUS: no clear quantifier, or plural-quantity wording ("the three X") →
     *   Round-22: a bare text selector matching MULTIPLE open tasks expands to ALL of them
     *   (the user named a class); single-match selectors are untouched.
     */
    enum class QuantifierType { ALL, SINGULAR, AMBIGUOUS }

    /** One resolved operation: real targets + what changes. */
    @Serializable
    data class ResolvedOp(
        val verb: String,
        /** Human summary for the preview, e.g. "Complete 3 tasks". */
        val summary: String,
        /** Target ids in resolution order (from selectors or T-indices). */
        val targetIds: List<String>,
        /** Real titles for the preview (never model-invented text for targets). */
        val targetTitles: List<String>,
        /** Before→after lines for the preview: "Task X: due 2026-12-19 → 2026-12-26". */
        val changes: List<String>,
        /** Op-specific payload the applier needs (ISO dueAt, shift, notes...). */
        val dueAt: String = "",
        val shiftDays: Int? = null,
        val shiftWeeks: Int? = null,
        val title: String = "",
        val notes: String = "",
        val notesMode: String = "replace",
        val recurrence: String = ""
    )

    /** Resolved plan: every op resolved against real rows; zero matches aborts. */
    @Serializable
    data class ResolvedPlan(
        val reply: String = "",
        val ops: List<ResolvedOp> = emptyList(),
        val totalAffected: Int = 0,
        /** Pinned plan time (the same `now` used for resolution) — appliers
         *  must use this instead of System.currentTimeMillis() so a pure test
         *  can pin the clock and recurring completions are deterministic. */
        val nowMillis: Long = 0L
    )

    /**
     * Resolve a validated plan against current rows.
     *
     * Rules:
     *  - Selectors resolve against [allTasks]; T-indices resolve against the candidate
     *    list the app offered (the same list rendered into the prompt).
     *  - A target that matches NOTHING is an honest failure (Invalid) — the model asked
     *    to act on something that does not exist; nothing is applied.
     *  - "list" is answered by the app rendering the DB (see BulkTaskExecutor.listAnswer);
     *    the model only shapes the selector.
     *
     * Returns Result.success(ResolvedPlan) or Result.failure(reason) — failure means
     * NOTHING changes.
     */
    fun preview(
        plan: BulkTaskPlan,
        allTasks: List<TaskEntity>,
        candidates: List<TaskEntity>,
        nowMillis: Long,
        defaultZone: String,
        userInstruction: String = ""
    ): Result<ResolvedPlan> {
        val resolvedOps = mutableListOf<ResolvedOp>()
        val affectedIds = mutableSetOf<String>()
        
        // Round-4q: detect "all" instructions and extract the fragment for coverage safeguard.
        // Example: "mark all R4Zebra tasks done" -> fragment = "R4Zebra"
        val allFragment = extractAllFragment(userInstruction)
        
        // Round-4r: detect quantifier type for text-target resolution.
        val quantifier = extractQuantifier(userInstruction)
        
        for ((i, op) in plan.ops.withIndex()) {
            val verb = op.verb.trim().lowercase()
            // Round-4l: resolve targets. Indices resolve against the candidate
            // list the app actually sent; selector-only targets resolve against
            // the whole DB. When candidates were NOT sent, an index-shaped
            // reference is an honest per-target failure (nothing is guessed).
            val targets = mutableListOf<TaskEntity>()
            val targetErrors = mutableListOf<String>()
            for ((tIdx, target) in op.targets.withIndex()) {
                if (target.indices.isNotEmpty()) {
                    if (candidates.isEmpty()) {
                        return Result.failure(
                            RuntimeException("Operation ${i + 1}: I was given task references (like ${target.indices.first()}) but no candidate list was sent, so I can't tell which tasks they mean. Nothing was changed.")
                        )
                    }
                    val r = TaskSelectorEvaluator.resolveIndices(target.indices, candidates)
                    if (r.isFailure) {
                        return Result.failure(
                            RuntimeException("Operation ${i + 1}: ${r.exceptionOrNull()?.message}. Nothing was changed.")
                        )
                    }
                    val resolved = r.getOrThrow()
                    
                    // Round-4o: when a target carries BOTH indices AND a filter (selector or text),
                    // resolve by INTERSECTION: the target resolves to exactly those indexed candidates
                    // that ALSO match the filter. This handles the model's inconsistent addressing modes
                    // without failing a plan whose intent is unambiguous.
                    val hasFilter = target.selector.isNotBlank() || target.text.isNotBlank() || target.recurrence.isNotBlank()
                    if (hasFilter) {
                        // Build a synthetic selector from the target's filter fields and resolve
                        // against the indexed candidates only.
                        val filterSelector = Selector(
                            selector = target.selector,
                            text = target.text,
                            recurrence = target.recurrence,
                            indices = emptyList()
                        )
                        val filtered = TaskSelectorEvaluator.resolve(filterSelector, resolved, nowMillis, defaultZone)
                        if (filtered.isEmpty()) {
                            // Empty intersection: honest per-target failure, zero mutations.
                            targetErrors += "task ${target.indices.joinToString { it }} (\"${resolved.firstOrNull()?.title ?: "?"}\") doesn't match the filter"
                        } else {
                            targets += filtered
                        }
                    } else {
                        // No filter: cross-check title text if present (round-4l behavior).
                        if (target.text.isNotBlank()) {
                            val needle = TaskSelectorEvaluator.normalize(target.text)
                            val hit = resolved.any { TaskSelectorEvaluator.normalize(it.title).contains(needle) }
                            if (!hit) {
                                targetErrors += "task ${target.indices.joinToString { it }} (\"${resolved.firstOrNull()?.title ?: "?"}\") doesn't match \"${target.text}\""
                            }
                        }
                        targets += resolved
                    }
                } else {
                    targets += TaskSelectorEvaluator.resolve(target, allTasks, nowMillis, defaultZone)
                }
            }
            if (targetErrors.isNotEmpty()) {
                return Result.failure(
                    RuntimeException("Operation ${i + 1}: ${targetErrors.joinToString("; ")}. Nothing was changed.")
                )
            }
            var distinct = targets.distinctBy { it.id }
            
            // Round-4q: "all" coverage safeguard — when the user instruction is an "all <fragment>"
            // bulk instruction, candidates were sent, and the resolved plan covers a proper subset
            // of candidates whose titles match the fragment, expand to ALL matching candidates.
            if (allFragment != null && candidates.isNotEmpty()) {
                val expanded = expandAllCoverage(verb, distinct, candidates, allTasks, allFragment)
                if (expanded != null) {
                    distinct = expanded
                }
            }
            
            // Round-4r + Round-22: quantifier-aware target resolution.
            // Round-4r originally trimmed non-"all" text selectors to the FIRST
            // candidate. Round-22: that silently half-executed bare plural
            // instructions like "mark the three R4Zebra tasks done" (only 1 of 3
            // matched). New rule: when a text selector resolves to MULTIPLE open
            // candidates, expand to ALL of them (the user named a class); keep
            // single-match selectors untouched. Index selectors are never
            // touched. Explicit "first"/"last" singular wording still resolves
            // to one task (handled by the SINGULAR branch below).
            val usedIndices = op.targets.any { it.indices.isNotEmpty() }
            if (!usedIndices && quantifier != QuantifierType.ALL && candidates.isNotEmpty()) {
                val textTargets = op.targets.mapNotNull { it.text.takeIf { t -> t.isNotBlank() } }
                if (textTargets.isNotEmpty()) {
                    val matches = candidates.filter { candidate ->
                        textTargets.any { needle ->
                            TaskSelectorEvaluator.normalize(candidate.title).contains(
                                TaskSelectorEvaluator.normalize(needle)
                            )
                        }
                    }
                    if (matches.isNotEmpty()) {
                        distinct = if (quantifier == QuantifierType.SINGULAR) {
                            // Explicit singular wording: one task only.
                            listOf(matches.first())
                        } else {
                            // Round-22 multi-match expansion: bare plural or
                            // ambiguous text selector that matches several open
                            // tasks resolves to ALL of them.
                            matches
                        }
                    }
                }
            }
            
            if (distinct.isEmpty() && verb != "list" && verb != "create") {
                return Result.failure(
                    RuntimeException("Operation ${i + 1} ($verb) matched no tasks. Nothing was changed.")
                )
            }
            // Round-4p: removed the redundant indices+recurrence check here.
            // Round-4o's intersection logic (lines 109-125) already handles
            // indices + recurrence correctly: genuine filters resolve by
            // intersection, and round-4p's parser normalization strips
            // recurrence="none" before it reaches the executor.
            val changes = buildChanges(verb, op, distinct, nowMillis)
            resolvedOps += ResolvedOp(
                verb = verb,
                summary = summaryFor(verb, distinct.size, op),
                targetIds = distinct.map { it.id },
                targetTitles = distinct.map { it.title },
                changes = changes,
                dueAt = op.dueAt,
                shiftDays = op.shiftDays,
                shiftWeeks = op.shiftWeeks,
                title = op.title,
                notes = op.notes,
                notesMode = op.notesMode,
                recurrence = op.recurrence
            )
            affectedIds += distinct.map { it.id }
        }
        return Result.success(
            ResolvedPlan(
                reply = plan.reply,
                ops = resolvedOps,
                totalAffected = affectedIds.size + resolvedOps.count { it.verb == "create" },
                nowMillis = nowMillis
            )
        )
    }

    private fun buildChanges(
        verb: String,
        op: BulkOp,
        targets: List<TaskEntity>,
        nowMillis: Long
    ): List<String> = buildChangesInternal(verb, op, targets, nowMillis)

    /**
     * Round 6 Part 0: localized change lines via [strings]. The per-item
     * content (titles, dates) stays as-is; the frames are localized.
     */
    fun localizedBuildChanges(
        strings: BulkStrings,
        verb: String,
        op: BulkOp,
        targets: List<TaskEntity>,
        nowMillis: Long
    ): List<String> {
        val base = buildChangesInternal(verb, op, targets, nowMillis)
        return base.map { line ->
            when (verb) {
                "complete" -> strings.changeComplete(line.substringAfter(':').trim())
                "reopen" -> strings.changeReopen(line.substringAfter(':').trim())
                "delete" -> strings.changeDelete(line.substringAfter(':').trim())
                "reschedule" -> line
                "edit" -> line
                "create" -> line
                "list" -> line
                else -> line
            }
        }
    }

    private fun buildChangesInternal(
        verb: String,
        op: BulkOp,
        targets: List<TaskEntity>,
        nowMillis: Long
    ): List<String> = when (verb) {
        "complete" -> targets.map { "Complete: ${it.title}" }
        "reopen" -> targets.map { "Reopen: ${it.title}" }
        "delete" -> targets.map { "Delete: ${it.title}" }
        "reschedule" -> targets.map { t ->
            val before = t.dueAtLocal ?: "no date"
            val after = when {
                // Defect 2: preview must equal apply. For dueAt moves, use
                // ReschedulePlanner.moveTo (preserves time-of-day when the model
                // gives a date-only target) — same function the applier uses.
                op.dueAt.isNotBlank() -> {
                    val parsed = BulkTaskPlanParser.parseIsoLocal(op.dueAt)
                    if (parsed == null) before
                    else {
                        val hasTime = BulkTaskPlanParser.hasExplicitTime(op.dueAt)
                        val moved = ReschedulePlanner.moveTo(parsed, hasTime, t.dueAtLocal)
                        moved ?: before
                    }
                }
                else -> ReschedulePlanner.shift(t, op.shiftDays ?: 0, op.shiftWeeks ?: 0) ?: before
            }
            "${t.title}: $before → $after"
        }
        "edit" -> targets.map { t ->
            val parts = mutableListOf<String>()
            if (op.title.isNotBlank()) parts.add("title → \"${op.title}\"")
            if (op.notes.isNotBlank()) {
                val mode = if (op.notesMode.equals("append", true)) "append" else "replace"
                parts.add("notes ($mode) → \"${op.notes.take(40)}\"")
            }
            if (op.recurrence.isNotBlank()) parts.add("recurrence → ${op.recurrence}")
            val changeText = parts.joinToString(", ")
            "${t.title}: $changeText"
        }
        "create" -> listOf("Create: \"${op.title}\"${op.dueAt.takeIf { it.isNotBlank() }?.let { " (due $it)" } ?: ""}")
        "list" -> targets.map { it.title }
        else -> emptyList()
    }

    private fun summaryFor(verb: String, count: Int, op: BulkOp): String = when (verb) {
        "create" -> "Create ${if (op.title.isNotBlank()) 1 else 0} task(s)"
        "complete" -> "Complete $count task(s)"
        "reopen" -> "Reopen $count task(s)"
        "delete" -> "Delete $count task(s)"
        "reschedule" -> "Reschedule $count task(s)"
        "edit" -> "Edit $count task(s)"
        "list" -> "List $count task(s)"
        else -> "$verb $count"
    }

    /**
     * Round 6 Part 0: localized summary via [strings]. Same semantics as
     * [summaryFor] but the frame comes from the resource provider. The verb
     * is the resolved action word; the sentence frame is localized.
     */
    fun localizedSummaryFor(strings: BulkStrings, verb: String, count: Int, op: BulkOp): String {
        return when (verb) {
            "create" -> strings.summaryCreate(count, op.title.isNotBlank())
            "complete" -> strings.summaryComplete(count)
            "reopen" -> strings.summaryReopen(count)
            "delete" -> strings.summaryDelete(count)
            "reschedule" -> strings.summaryReschedule(count)
            "edit" -> strings.summaryEdit(count)
            "list" -> strings.summaryList(count)
            else -> strings.summaryGeneric(verb, count)
        }
    }

    /**
     * Render a "list" answer FROM THE DB (the model may shape the selector only,
     * never the list content). Returns a plain-text list of real titles.
     */
    fun listAnswer(targets: List<TaskEntity>): String =
        if (targets.isEmpty()) {
            "No tasks match that filter."
        } else {
            targets.joinToString("\n") { t ->
                val due = t.dueAtLocal?.take(10) ?: "no date"
                val done = if (t.isDone) " ✓" else ""
                "• ${t.title} (due $due)$done"
            }
        }

    /**
     * Round 6 Part 0: localized list answer via [strings].
     */
    fun localizedListAnswer(strings: BulkStrings, targets: List<TaskEntity>): String =
        if (targets.isEmpty()) {
            strings.listAnswerNoMatch()
        } else {
            targets.joinToString("\n") { t ->
                val due = t.dueAtLocal?.take(10) ?: strings.listAnswerNoDate()
                val done = if (t.isDone) " ✓" else ""
                strings.listAnswerItem(t.title, due, done)
            }
        }

    /**
     * Extract the fragment from an "all <fragment>" instruction (EN) or
     * "todas/todos/cada <fragment>" instruction (ES).
     *
     * Examples:
     *   "mark all R4Zebra tasks done" -> "R4Zebra"
     *   "delete all overdue tasks" -> "overdue"
     *   "complete all tasks" -> null (no fragment to match)
     *   "marca todas las tareas R4Zebra como completadas" -> "R4Zebra"
     *   "elimina todos los recordatorios vencidos" -> "vencidos"
     *
     * Returns null if the instruction has no "all"-shaped quantifier or no
     * meaningful fragment after it.
     */
    internal fun extractAllFragment(instruction: String): String? {
        val trimmed = instruction.trim()

        // Round 5 (bilingual): find the "all" marker — English "all" or Spanish
        // "todas/todos/cada" — anywhere in the instruction (case-insensitive,
        // word boundary). Whole-word match so "finally"/"Allstate" never trigger.
        val marker = Regex("""\b(all|tod[oa]s?|cada)\b""", RegexOption.IGNORE_CASE)
            .find(trimmed) ?: return null
        val afterMarker = trimmed.substring(marker.range.last + 1).trim()
        if (afterMarker.isEmpty()) return null

        // Two word classes after the "all" marker:
        //  1. TRAILING state verbs/adjectives ("done", "deleted", "completed",
        //     "como", "hechas", "completadas", ...) — these END the fragment.
        //  2. OBJECT nouns ("tasks"/"task"/"tarea"/"tareas"/"recordatorio(s)")
        //     and articles ("las"/"los"/...) — these are the bulk-target head
        //     words, NOT part of the fragment, so they are SKIPPED (not break).
        // Round 5c: "todas las tareas R4Zebra" has the noun "tareas" BEFORE the
        // fragment "R4Zebra"; breaking on it yielded a null fragment and the
        // deterministic Spanish plan fell through to the (garbling) model.
        val trailingStopWords = setOf(
            // English
            "done", "deleted", "completed", "resolved",
            // Spanish
            "como", "hechas", "hecho", "hecha", "hechos", "completadas",
            "completado", "completada", "completados", "eliminadas",
            "eliminados"
        )
        val skipWords = setOf(
            // Object nouns (the bulk-target head word)
            "tasks", "task", "tarea", "tareas", "recordatorio", "recordatorios",
            // Articles
            "las", "los", "el", "la", "un", "una", "unos", "unas"
        )
        val fragments = mutableListOf<String>()
        var current = StringBuilder()
        var i = 0

        while (i < afterMarker.length) {
            val word = afterMarker.substring(i).takeWhile { !it.isWhitespace() }
            val lower = word.lowercase().trim(',', '.', ';', ':', '!', '¿', '¡', '(', ')')

            // Stop at trailing state verbs/adjectives.
            if (lower in trailingStopWords) {
                if (current.isNotEmpty()) {
                    fragments.add(current.toString())
                    current = StringBuilder()
                }
                break
            }

            // Round 5c: skip object nouns and articles — they are not the fragment.
            // "todas las tareas R4Zebra" -> fragment "R4Zebra".
            if (lower in skipWords) {
                i += word.length + 1
                continue
            }

            current.append(word).append(" ")
            i += word.length + 1
        }

        if (current.isNotEmpty()) fragments.add(current.toString())

        // Return the first meaningful fragment (usually the task name/pattern)
        return fragments.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
    }

    /**
     * Check if a task title matches the "all" fragment.
     *
     * Matching rules:
     *   - Case-insensitive substring match
     *   - For "overdue", check if the task is overdue (due date in the past)
     *   - For other fragments, check if the title contains the fragment
     */
    private fun matchesAllFragment(task: TaskEntity, fragment: String): Boolean {
        val normalizedFragment = fragment.trim().lowercase()
        
        // Special case: "overdue" checks if task is past due
        if (normalizedFragment == "overdue") {
            val dueAt = task.dueAtLocal ?: return false
            val dueMillis = BulkTaskPlanParser.parseIsoLocal(dueAt)?.let {
                it.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            } ?: return false
            return dueMillis < System.currentTimeMillis()
        }
        
        // General case: case-insensitive substring match
        val normalizedTitle = task.title.trim().lowercase()
        return normalizedTitle.contains(normalizedFragment)
    }

    /**
     * Expand the resolved targets to ALL matching candidates when the user said "all".
     *
     * Rules:
     *   - Only add real candidate rows (never invent tasks)
     *   - Never add done tasks to complete ops
     *   - Never add open tasks to reopen ops
     *   - If the resolved set already covers all matching candidates, return null (no expansion needed)
     *   - If the resolved set is a proper subset, expand to all matching candidates
     *
     * Returns null if no expansion is needed, otherwise the expanded list.
     */
    private fun expandAllCoverage(
        verb: String,
        resolved: List<TaskEntity>,
        candidates: List<TaskEntity>,
        allTasks: List<TaskEntity>,
        fragment: String
    ): List<TaskEntity>? {
        // Find all candidates that match the fragment
        val matching = candidates.filter { matchesAllFragment(it, fragment) }
        // Round 5c: for done-state constraints, also look at the FULL task list,
        // not just the open-only prefilter. A reopen instruction must be able to
        // reach already-done tasks that never appear in the candidates.
        val fullMatching = allTasks.filter { matchesAllFragment(it, fragment) }

        if (matching.isEmpty() && fullMatching.isEmpty()) return null

        // Filter matching candidates based on the verb's constraints
        val eligibleMatching = when (verb) {
            "complete" -> matching.filter { !it.isDone }
            "reopen" -> fullMatching.filter { it.isDone }
            else -> matching
        }

        // Round 5c: enforce the verb's done-state constraint on the RESOLVED set
        // too, not just on expansion. The deterministic Spanish path resolves a
        // text selector against the whole DB (allTasks), so a complete op can pick
        // up already-done tasks and a reopen op can pick up open tasks. Indices
        // resolve against the open-only prefilter and are unaffected.
        val eligibleIds = eligibleMatching.map { it.id }.toSet()
        val resolvedIds = resolved.map { it.id }.toSet()
        val hasDoneConstraint = verb == "complete" || verb == "reopen"
        if (hasDoneConstraint) {
            val filtered = resolved.filter { it.id in eligibleIds }
            if (filtered.size != resolved.size) {
                // Removed ineligible (done-for-complete / open-for-reopen) rows.
                return filtered.ifEmpty { null }
            }
        }

        // Check if the resolved set already covers all eligible candidates
        if (resolvedIds.containsAll(eligibleIds)) {
            return null // Already complete, no expansion needed
        }

        // Check if resolved is a proper subset (some but not all)
        if (resolvedIds.any { it in eligibleIds } && !resolvedIds.containsAll(eligibleIds)) {
            // Expand: return all eligible candidates
            return eligibleMatching
        }

        return null
    }

    /**
     * Round-4r: Detect the quantifier type from a user instruction.
     *
     * Rules (conservative, ordered):
     * - ALL: instruction contains an "all"-shaped quantifier as a whole word
     *   (English all/every/each, Spanish todo/todos/toda/todas/cada) → no trimming;
     *   the 4q coverage safeguard applies when a fragment is present
     * - SINGULAR: instruction contains "first"/"primera"/"primero", "the X", or "one"
     * - AMBIGUOUS: everything else → resolve to first match only (never silently expand)
     *
     * SINGULAR and AMBIGUOUS resolve identically (first match only); the ALL check is
     * the only behavioral branch. Spanish quantifiers are included because the app is
     * bilingual — ViewModels' bulk-intent gate already recognises the same Spanish set
     * (todas?/todos?/cada), and without them a Spanish "todas las tareas" instruction
     * would regress from all-matches to first-match-only.
     *
     * Examples:
     *   "mark all R4Zebra tasks done" -> ALL
     *   "mark every R4Zebra task done" -> ALL
     *   "marca todas las tareas R4Zebra como hechas" -> ALL
     *   "mark the first R4Zebra task done" -> SINGULAR
     *   "marca la primera tarea R4Zebra como hecha" -> SINGULAR
     *   "reopen the first R4Zebra task" -> SINGULAR
     *   "mark R4Zebra tasks done" -> AMBIGUOUS
     *   "delete all overdue tasks" -> ALL
     */
    fun extractQuantifier(instruction: String): QuantifierType {
        val trimmed = instruction.trim()
        val lower = trimmed.lowercase()
        
        // Check for "all"-shaped quantifiers first (word boundary). Whole-word match
        // so "install"/"finally"/"Allstate" never trigger it.
        val allPattern = Regex("""\b(all|every|each|tod[oa]s?|cada)\b""")
        if (allPattern.containsMatchIn(lower)) {
            return QuantifierType.ALL
        }
        
        // Check for singular markers (English + Spanish "first")
        // Round-22: "the three X", "the two X" etc. are PLURAL quantity wording,
        // not singular — a bare "the" before a cardinal number must not make the
        // instruction SINGULAR. Only "the X" where X is not a number/quantity
        // counts as singular-shaped.
        val singularPatterns = listOf(
            Regex("""\b(first|primera?|primero?)\b"""),
            Regex("""\bone\b"""),
            // "the <word>" but NOT "the <cardinal>" — "the three tasks" is plural.
            Regex("""\bthe\s+(?!(one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|few|several|couple)\b)\w+\b""")
        )
        
        for (pattern in singularPatterns) {
            if (pattern.containsMatchIn(lower)) {
                return QuantifierType.SINGULAR
            }
        }
        
        // Default: ambiguous (conservative, never silently expand)
        return QuantifierType.AMBIGUOUS
    }
}