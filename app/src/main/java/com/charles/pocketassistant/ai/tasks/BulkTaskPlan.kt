package com.charles.pocketassistant.ai.tasks

import kotlinx.serialization.Serializable

/**
 * Round 4: pure plan model for bulk task operations.
 *
 * The model never sees or writes task ids — it selects targets by [Selector]
 * (group filters) or by index into the candidate list the app pre-filtered.
 * Indices are T1..Tn; an index outside that range is a parse failure.
 *
 * All-or-nothing: [BulkTaskPlanParser] rejects the ENTIRE plan when any op is
 * invalid, so a partial failure can never leave the DB half-modified.
 */
@Serializable
data class BulkTaskPlan(
    val reply: String = "",
    val ops: List<BulkOp> = emptyList()
)

@Serializable
data class BulkOp(
    val verb: String = "",
    /** New-task title (create only). */
    val title: String = "",
    val notes: String = "",
    /** "replace" (default) or "append" — edit only. */
    val notesMode: String = "replace",
    /** ISO-8601 local date-time, e.g. "2027-03-25T09:00" (create/reschedule). */
    val dueAt: String = "",
    /** Recurrence for create/edit: "annual" or "none" (optional). */
    val recurrence: String = "",
    val targets: List<Selector> = emptyList(),
    /** Shift the due date by N days (reschedule; negative = earlier). */
    val shiftDays: Int? = null,
    /** Shift the due date by N weeks (reschedule; negative = earlier). */
    val shiftWeeks: Int? = null
)

/**
 * One target selector. A target matches when:
 *  - [indices] non-empty: the task's candidate index (T1..Tn) is listed, OR
 *  - every non-empty field below matches:
 *    - [selector]: group filter (open/done/overdue/today/this_week/date_after:…/date_before:…)
 *    - [text]: case+accent-insensitive substring of title or notes
 *    - [recurrence]: "annual" | "any" | "none"
 *
 * An empty selector (no indices, no fields) matches NOTHING — the app rejects
 * the whole plan rather than silently touching every task.
 */
@Serializable
data class Selector(
    val selector: String = "",
    val text: String = "",
    val recurrence: String = "",
    val indices: List<String> = emptyList()
)

/**
 * Stable failure codes for [PlanResult.Invalid]. The UI maps these to
 * localized strings; the [PlanResult.Invalid.message] stays English so
 * logs/tests keep their existing assertions. Round-5b defect: Spanish
 * users saw English-only failure reasons.
 */
enum class PlanReason {
    /** The model's reply had no JSON block at all. */
    NO_JSON,

    /** The JSON block could not be decoded (malformed JSON). */
    BAD_JSON,

    /** The plan decoded but proposed no operations and no reply. */
    NO_OPS,

    /** The plan decoded but failed semantic validation (bad verb, selector, index, ...). */
    INVALID_PLAN
}

/** Result of parsing + validating a raw model response. */
sealed class PlanResult {
    /** Plan is valid; [plan] is ready for resolution + preview. */
    data class Valid(val plan: BulkTaskPlan) : PlanResult()

    /**
     * Plan could not be parsed or validated. [code] is a stable reason the UI
     * localizes; [message] is the honest English detail (never shown raw to
     * es users — the UI maps [code] to a localized string). NOTHING changes in
     * the database.
     */
    data class Invalid(val code: PlanReason, val message: String) : PlanResult()
}