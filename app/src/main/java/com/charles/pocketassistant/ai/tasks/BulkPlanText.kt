package com.charles.pocketassistant.ai.tasks

import android.content.Context
import com.charles.pocketassistant.R

/**
 * Round 6 Part 0: Resource-backed bulk plan text renderer.
 *
 * This provides localized strings for bulk task operations (summaries, change lines,
 * list answers) while keeping the core logic pure. The executor methods can accept
 * a BulkStrings provider to render localized text.
 */
interface BulkStrings {
    fun summaryCreate(count: Int, hasTitle: Boolean): String
    fun summaryComplete(count: Int): String
    fun summaryReopen(count: Int): String
    fun summaryDelete(count: Int): String
    fun summaryReschedule(count: Int): String
    fun summaryEdit(count: Int): String
    fun summaryList(count: Int): String
    fun summaryGeneric(verb: String, count: Int): String

    fun changeComplete(title: String): String
    fun changeReopen(title: String): String
    fun changeDelete(title: String): String

    fun listAnswerNoMatch(): String
    fun listAnswerItem(title: String, due: String, doneMarker: String): String
    fun listAnswerNoDate(): String

    // Round 6c: Card frame strings
    fun cardDefaultHeader(): String
    fun cardConfirmOrIgnore(): String
    fun cardConfirmApply(): String
    fun cardAndMore(count: Int): String

    // Round 6c: Feedback strings
    fun feedbackDismissed(): String
    fun feedbackCouldNotApplyBulk(): String
    fun feedbackCouldNotApplyAction(): String
    fun feedbackUndoMissing(): String
    fun feedbackCouldNotUndoBulk(): String
}

/**
 * Resource-backed implementation of [BulkStrings] using Android string resources.
 * This is the production implementation used by the UI.
 */
class ContextBulkStrings(private val context: Context) : BulkStrings {
    override fun summaryCreate(count: Int, hasTitle: Boolean): String {
        return if (hasTitle) {
            context.getString(R.string.bulk_summary_create_with_title)
        } else {
            context.getString(R.string.bulk_summary_create, count)
        }
    }

    override fun summaryComplete(count: Int): String =
        context.getString(R.string.bulk_summary_complete, count)

    override fun summaryReopen(count: Int): String =
        context.getString(R.string.bulk_summary_reopen, count)

    override fun summaryDelete(count: Int): String =
        context.getString(R.string.bulk_summary_delete, count)

    override fun summaryReschedule(count: Int): String =
        context.getString(R.string.bulk_summary_reschedule, count)

    override fun summaryEdit(count: Int): String =
        context.getString(R.string.bulk_summary_edit, count)

    override fun summaryList(count: Int): String =
        context.getString(R.string.bulk_summary_list, count)

    override fun summaryGeneric(verb: String, count: Int): String =
        context.getString(R.string.bulk_summary_generic, verb, count)

    override fun changeComplete(title: String): String =
        context.getString(R.string.bulk_change_complete, title)

    override fun changeReopen(title: String): String =
        context.getString(R.string.bulk_change_reopen, title)

    override fun changeDelete(title: String): String =
        context.getString(R.string.bulk_change_delete, title)

    override fun listAnswerNoMatch(): String =
        context.getString(R.string.bulk_list_answer_no_match)

    override fun listAnswerItem(title: String, due: String, doneMarker: String): String =
        context.getString(R.string.bulk_list_answer_item, title, due, doneMarker)

    override fun listAnswerNoDate(): String =
        context.getString(R.string.bulk_list_answer_no_date)

    // Round 6c: Card frame strings
    override fun cardDefaultHeader(): String =
        context.getString(R.string.bulk_card_default_header)

    override fun cardConfirmOrIgnore(): String =
        context.getString(R.string.bulk_confirm_or_ignore)

    override fun cardConfirmApply(): String =
        context.getString(R.string.bulk_confirm_apply)

    override fun cardAndMore(count: Int): String =
        context.getString(R.string.bulk_and_more, count)

    // Round 6c: Feedback strings
    override fun feedbackDismissed(): String =
        context.getString(R.string.bulk_dismissed)

    override fun feedbackCouldNotApplyBulk(): String =
        context.getString(R.string.bulk_could_not_apply)

    override fun feedbackCouldNotApplyAction(): String =
        context.getString(R.string.bulk_could_not_apply_action)

    override fun feedbackUndoMissing(): String =
        context.getString(R.string.bulk_undo_missing)

    override fun feedbackCouldNotUndoBulk(): String =
        context.getString(R.string.bulk_could_not_undo)
}

/**
 * English-only fallback implementation for tests and legacy callers.
 * This preserves the original behavior when localization is not available.
 */
object EnglishBulkStrings : BulkStrings {
    override fun summaryCreate(count: Int, hasTitle: Boolean): String {
        return if (hasTitle) {
            "Create 1 task"
        } else {
            "Create $count task(s)"
        }
    }

    override fun summaryComplete(count: Int): String = "Complete $count task(s)"
    override fun summaryReopen(count: Int): String = "Reopen $count task(s)"
    override fun summaryDelete(count: Int): String = "Delete $count task(s)"
    override fun summaryReschedule(count: Int): String = "Reschedule $count task(s)"
    override fun summaryEdit(count: Int): String = "Edit $count task(s)"
    override fun summaryList(count: Int): String = "List $count task(s)"
    override fun summaryGeneric(verb: String, count: Int): String = "$verb $count"

    override fun changeComplete(title: String): String = "Complete: $title"
    override fun changeReopen(title: String): String = "Reopen: $title"
    override fun changeDelete(title: String): String = "Delete: $title"

    override fun listAnswerNoMatch(): String = "No tasks match that filter."
    override fun listAnswerItem(title: String, due: String, doneMarker: String): String =
        "• $title (due $due)$doneMarker"
    override fun listAnswerNoDate(): String = "no date"

    // Round 6c: Card frame strings
    override fun cardDefaultHeader(): String = "Here is what I would change:"
    override fun cardConfirmOrIgnore(): String = "Confirm to apply, or ignore to discard."
    override fun cardConfirmApply(): String = "Confirm to apply."
    override fun cardAndMore(count: Int): String = "… and $count more."

    // Round 6c: Feedback strings
    override fun feedbackDismissed(): String = "Dismissed."
    override fun feedbackCouldNotApplyBulk(): String = "Could not apply the bulk change."
    override fun feedbackCouldNotApplyAction(): String = "Could not apply this action."
    override fun feedbackUndoMissing(): String = "Undo data is missing or corrupt."
    override fun feedbackCouldNotUndoBulk(): String = "Could not undo the bulk change."
}
