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
}
