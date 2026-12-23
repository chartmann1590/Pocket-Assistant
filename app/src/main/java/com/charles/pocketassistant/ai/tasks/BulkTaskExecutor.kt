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
        defaultZone: String
    ): Result<ResolvedPlan> {
        val resolvedOps = mutableListOf<ResolvedOp>()
        val affectedIds = mutableSetOf<String>()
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
            val distinct = targets.distinctBy { it.id }
            if (distinct.isEmpty() && verb != "list" && verb != "create") {
                return Result.failure(
                    RuntimeException("Operation ${i + 1} ($verb) matched no tasks. Nothing was changed.")
                )
            }
            // Round-4l: the parser folds index-shaped selectors into indices
            // (normalizeTarget), so a target that carries ONLY a recurrence field
            // (no selector, no text) is a genuine model mistake. The executor
            // rejects it honestly instead of guessing. Round-4o: indices + filter
            // now resolves by intersection, so only indices + recurrence alone
            // (no selector, no text) is rejected.
            for (target in op.targets) {
                val hasIndices = target.indices.any { it.isNotBlank() }
                val hasOnlyRecurrence = target.recurrence.isNotBlank() && target.selector.isBlank() && target.text.isBlank()
                if (hasIndices && hasOnlyRecurrence) {
                    return Result.failure(
                        RuntimeException("Operation ${i + 1}: target mixes explicit indices with a recurrence filter; pick one. Nothing was changed.")
                    )
                }
            }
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
}