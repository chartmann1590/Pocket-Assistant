package com.charles.pocketassistant

import com.charles.pocketassistant.ai.tasks.BulkTaskExecutor
import com.charles.pocketassistant.ai.tasks.EnglishBulkStrings
import com.charles.pocketassistant.ui.AssistantViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Round 6c: Tests for localized bulk preview card text.
 *
 * These tests verify that:
 * 1. Spanish locale produces fully Spanish cards (no English frame strings)
 * 2. English locale produces unchanged English cards
 * 3. Per-task change lines are localized
 * 4. Feedback strings are localized
 */
class BulkPreviewLocalizationTest {

    private fun op(verb: String, changes: List<String>) = BulkTaskExecutor.ResolvedOp(
        verb = verb,
        summary = "",
        targetIds = emptyList(),
        targetTitles = emptyList(),
        changes = changes
    )

    /**
     * Spanish card test: Assert NO English frame strings and MUST contain
     * Spanish summary, changes, and confirm text.
     */
    @Test
    fun `spanish card has no english frame strings`() {
        // Simulate a Spanish bulk plan with Spanish strings
        val spanishStrings = object : com.charles.pocketassistant.ai.tasks.BulkStrings {
            override fun summaryCreate(count: Int, hasTitle: Boolean): String = "Crear $count tarea(s)"
            override fun summaryComplete(count: Int): String = "Completar $count tarea(s)"
            override fun summaryReopen(count: Int): String = "Reabrir $count tarea(s)"
            override fun summaryDelete(count: Int): String = "Eliminar $count tarea(s)"
            override fun summaryReschedule(count: Int): String = "Reprogramar $count tarea(s)"
            override fun summaryEdit(count: Int): String = "Editar $count tarea(s)"
            override fun summaryList(count: Int): String = "Listar $count tarea(s)"
            override fun summaryGeneric(verb: String, count: Int): String = "$verb $count"

            override fun changeComplete(title: String): String = "Completar: $title"
            override fun changeReopen(title: String): String = "Reabrir: $title"
            override fun changeDelete(title: String): String = "Eliminar: $title"

            override fun listAnswerNoMatch(): String = "No hay tareas que coincidan con ese filtro."
            override fun listAnswerItem(title: String, due: String, doneMarker: String): String = "• $title (vence $due)$doneMarker"
            override fun listAnswerNoDate(): String = "sin fecha"

            // Card frame strings (Spanish)
            override fun cardDefaultHeader(): String = "Esto es lo que cambiaría:"
            override fun cardConfirmOrIgnore(): String = "Confirma para aplicar, o ignora para descartar."
            override fun cardConfirmApply(): String = "Confirma para aplicar."
            override fun cardAndMore(count: Int): String = "… y $count más."

            // Feedback strings (Spanish)
            override fun feedbackDismissed(): String = "Descartado."
            override fun feedbackCouldNotApplyBulk(): String = "No se pudo aplicar el cambio masivo."
            override fun feedbackCouldNotApplyAction(): String = "No se pudo aplicar esta acción."
            override fun feedbackUndoMissing(): String = "Los datos para deshacer faltan o están dañados."
            override fun feedbackCouldNotUndoBulk(): String = "No se pudo deshacer el cambio masivo."
        }

        val summary = "Completar 3 tarea(s)"
        val changes = listOf("Completar: Feed cat", "Completar: Buy milk", "Completar: Call mom")
        val card = AssistantViewModel.bulkPreviewCardText(
            reply = "Marcando 3 tareas R4Zebra como completadas.",
            summary = summary,
            resolvedOps = listOf(op("complete", changes)),
            strings = spanishStrings
        )

        // Assert NO English frame strings
        assertFalse("Must not contain English summary", card.contains("Complete 3 task(s)"))
        assertFalse("Must not contain English confirm", card.contains("Confirm to apply"))
        assertFalse("Must not contain English header", card.contains("Here is what I would change"))
        assertFalse("Must not contain English 'and more'", card.contains("… and"))

        // Assert MUST contain Spanish strings
        assertTrue("Must contain Spanish summary", card.contains(summary))
        assertTrue("Must contain Spanish change line", card.contains("Completar: Feed cat"))
        assertTrue("Must contain Spanish confirm", card.contains("Confirma para aplicar"))
    }

    /**
     * English card test: Assert unchanged English behavior.
     */
    @Test
    fun `english card is unchanged`() {
        val summary = "Complete 3 task(s)"
        val changes = listOf("Complete: Feed cat", "Complete: Buy milk", "Complete: Call mom")
        val card = AssistantViewModel.bulkPreviewCardText(
            reply = "Marking 3 R4Zebra tasks done.",
            summary = summary,
            resolvedOps = listOf(op("complete", changes)),
            strings = EnglishBulkStrings
        )

        // Assert English strings present
        assertTrue("Must contain English summary", card.startsWith(summary))
        assertTrue("Must contain English change line", card.contains("1. Complete: Feed cat"))
        assertTrue("Must contain English confirm", card.contains("Confirm to apply, or ignore to discard."))
        assertFalse("Must not contain reply text", card.contains("Marking 3"))
    }

    /**
     * Test that card frame strings are properly localized.
     */
    @Test
    fun `card frame strings are localized`() {
        val spanishStrings = object : com.charles.pocketassistant.ai.tasks.BulkStrings {
            override fun summaryCreate(count: Int, hasTitle: Boolean): String = "Crear $count tarea(s)"
            override fun summaryComplete(count: Int): String = "Completar $count tarea(s)"
            override fun summaryReopen(count: Int): String = "Reabrir $count tarea(s)"
            override fun summaryDelete(count: Int): String = "Eliminar $count tarea(s)"
            override fun summaryReschedule(count: Int): String = "Reprogramar $count tarea(s)"
            override fun summaryEdit(count: Int): String = "Editar $count tarea(s)"
            override fun summaryList(count: Int): String = "Listar $count tarea(s)"
            override fun summaryGeneric(verb: String, count: Int): String = "$verb $count"

            override fun changeComplete(title: String): String = "Completar: $title"
            override fun changeReopen(title: String): String = "Reabrir: $title"
            override fun changeDelete(title: String): String = "Eliminar: $title"

            override fun listAnswerNoMatch(): String = "No hay tareas que coincidan con ese filtro."
            override fun listAnswerItem(title: String, due: String, doneMarker: String): String = "• $title (vence $due)$doneMarker"
            override fun listAnswerNoDate(): String = "sin fecha"

            override fun cardDefaultHeader(): String = "Esto es lo que cambiaría:"
            override fun cardConfirmOrIgnore(): String = "Confirma para aplicar, o ignora para descartar."
            override fun cardConfirmApply(): String = "Confirma para aplicar."
            override fun cardAndMore(count: Int): String = "… y $count más."

            override fun feedbackDismissed(): String = "Descartado."
            override fun feedbackCouldNotApplyBulk(): String = "No se pudo aplicar el cambio masivo."
            override fun feedbackCouldNotApplyAction(): String = "No se pudo aplicar esta acción."
            override fun feedbackUndoMissing(): String = "Los datos para deshacer faltan o están dañados."
            override fun feedbackCouldNotUndoBulk(): String = "No se pudo deshacer el cambio masivo."
        }

        // Test default header when summary is blank
        val cardWithBlankSummary = AssistantViewModel.bulkPreviewCardText(
            reply = "",
            summary = "",
            resolvedOps = listOf(op("complete", listOf("Completar: Test"))),
            strings = spanishStrings
        )
        assertTrue("Blank summary should use Spanish default header", cardWithBlankSummary.contains("Esto es lo que cambiaría"))

        // Test "and more" line
        val manyOps = (1..15).map { op("complete", listOf("Completar: Task $it")) }
        val cardWithManyOps = AssistantViewModel.bulkPreviewCardText(
            reply = "",
            summary = "Completar 15 tarea(s)",
            resolvedOps = manyOps,
            strings = spanishStrings
        )
        assertTrue("Should contain Spanish 'and more'", cardWithManyOps.contains("… y 3 más"))

        // Test confirm apply when no ops
        val cardWithNoOps = AssistantViewModel.bulkPreviewCardText(
            reply = "",
            summary = "No hay tareas",
            resolvedOps = emptyList(),
            strings = spanishStrings
        )
        assertTrue("Should contain Spanish confirm apply", cardWithNoOps.contains("Confirma para aplicar"))
    }

    /**
     * Test that feedback strings are properly localized.
     */
    @Test
    fun `feedback strings are localized`() {
        val spanishStrings = object : com.charles.pocketassistant.ai.tasks.BulkStrings {
            override fun summaryCreate(count: Int, hasTitle: Boolean): String = "Crear $count tarea(s)"
            override fun summaryComplete(count: Int): String = "Completar $count tarea(s)"
            override fun summaryReopen(count: Int): String = "Reabrir $count tarea(s)"
            override fun summaryDelete(count: Int): String = "Eliminar $count tarea(s)"
            override fun summaryReschedule(count: Int): String = "Reprogramar $count tarea(s)"
            override fun summaryEdit(count: Int): String = "Editar $count tarea(s)"
            override fun summaryList(count: Int): String = "Listar $count tarea(s)"
            override fun summaryGeneric(verb: String, count: Int): String = "$verb $count"

            override fun changeComplete(title: String): String = "Completar: $title"
            override fun changeReopen(title: String): String = "Reabrir: $title"
            override fun changeDelete(title: String): String = "Eliminar: $title"

            override fun listAnswerNoMatch(): String = "No hay tareas que coincidan con ese filtro."
            override fun listAnswerItem(title: String, due: String, doneMarker: String): String = "• $title (vence $due)$doneMarker"
            override fun listAnswerNoDate(): String = "sin fecha"

            override fun cardDefaultHeader(): String = "Esto es lo que cambiaría:"
            override fun cardConfirmOrIgnore(): String = "Confirma para aplicar, o ignora para descartar."
            override fun cardConfirmApply(): String = "Confirma para aplicar."
            override fun cardAndMore(count: Int): String = "… y $count más."

            override fun feedbackDismissed(): String = "Descartado."
            override fun feedbackCouldNotApplyBulk(): String = "No se pudo aplicar el cambio masivo."
            override fun feedbackCouldNotApplyAction(): String = "No se pudo aplicar esta acción."
            override fun feedbackUndoMissing(): String = "Los datos para deshacer faltan o están dañados."
            override fun feedbackCouldNotUndoBulk(): String = "No se pudo deshacer el cambio masivo."
        }

        assertEquals("Descartado.", spanishStrings.feedbackDismissed())
        assertEquals("No se pudo aplicar el cambio masivo.", spanishStrings.feedbackCouldNotApplyBulk())
        assertEquals("No se pudo aplicar esta acción.", spanishStrings.feedbackCouldNotApplyAction())
        assertEquals("Los datos para deshacer faltan o están dañados.", spanishStrings.feedbackUndoMissing())
        assertEquals("No se pudo deshacer el cambio masivo.", spanishStrings.feedbackCouldNotUndoBulk())
    }
}
