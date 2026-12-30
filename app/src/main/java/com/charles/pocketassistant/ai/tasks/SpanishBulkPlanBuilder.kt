package com.charles.pocketassistant.ai.tasks

import java.time.LocalDate

/**
 * Round 5c (Reina, Dec 23): deterministic plan for KNOWN Spanish bulk shapes,
 * built WITHOUT consulting the model. The on-device model mangles exactly these
 * shapes under the es prompt — the device test returned
 * {"reply":"Marcando las R4ZebrabrasasR4tascomohechasla"} (garbled text, zero
 * ops) for "marca todas las tareas R4Zebra como completadas" — so the shapes the
 * gate already recognises are resolved locally and the model is only asked about
 * shapes this builder does not know.
 *
 * Mirrors the English deterministic behaviour:
 *  - ALL quantifier -> fragment expansion over real candidates only (executor)
 *  - SINGULAR       -> first matching candidate (executor trim)
 *  - complete       -> open tasks only (executor prefilter is open-only)
 *  - reopen         -> done tasks only (selector "done" over the whole DB)
 *  - delete/list    -> real candidates only
 *
 * Returns null for anything outside its grammar, so the caller falls back to the
 * model path untouched. Never invents task ids: targets are selector/text-based
 * and resolved by [BulkTaskExecutor.preview] against the real DB rows.
 */
object SpanishBulkPlanBuilder {

    /**
     * Build a deterministic plan for [instruction], or null when the instruction
     * is not a known Spanish bulk shape. [today] is injected for tests.
     */
    fun buildOrNull(
        instruction: String,
        today: LocalDate = LocalDate.now(),
    ): BulkTaskPlan? {
        val lower = instruction.lowercase()
        val verb = detectVerb(lower) ?: return null
        val quantifier = BulkTaskExecutor.extractQuantifier(lower)

        // Fragment extraction: prefer the executor's "all"-shaped extractor
        // (it already handles articles + trailing state verbs), then fall back
        // to the builder's own Spanish extractor for SINGULAR shapes where
        // there is no "all" marker to anchor on ("marca la primera tarea X").
        val fragment = BulkTaskExecutor.extractAllFragment(instruction)
            ?: extractSpanishFragment(lower)

        // No scope signal at all -> not this builder's shape.
        if (fragment.isNullOrBlank() &&
            quantifier != BulkTaskExecutor.QuantifierType.ALL &&
            quantifier != BulkTaskExecutor.QuantifierType.SINGULAR
        ) {
            return null
        }

        val opVerb = when (verb) {
            "complete" -> "complete"
            "reopen" -> "reopen"
            "delete" -> "delete"
            else -> "list"
        }

        return BulkTaskPlan(
            reply = deterministicReply(opVerb, fragment),
            ops = listOf(
                BulkOp(
                    verb = opVerb,
                    // Reopen must target DONE tasks; the executor prefilter is
                    // open-only, so an explicit "done" selector is required there.
                    // Complete stays on the prefilter (open-only) by design.
                    targets = listOf(
                        Selector(
                            selector = if (opVerb == "reopen") "done" else "",
                            text = fragment ?: "",
                        )
                    ),
                )
            ),
        )
    }

    /**
     * Round 5c: Spanish fragment extraction for shapes WITHOUT an "all" marker
     * (singular: "marca la primera tarea R4Zebra como completada"). Tokenises
     * the instruction, drops Spanish bulk-grammar words (verbs, articles,
     * quantifiers, object nouns, trailing state adjectives), and returns the
     * remaining content word(s) as the fragment. Returns null when nothing
     * meaningful is left (the instruction carries no scope).
     */
    private fun extractSpanishFragment(lower: String): String? {
        // Words that are part of the bulk grammar, never part of a task title.
        val grammarWords = setOf(
            // Verbs / verb phrases
            "marca", "marcar", "marcado", "marcada", "marcados", "marcadas",
            "como", "completada", "completado", "completadas", "completados",
            "hecha", "hecho", "hechas", "hechos",
            "reabre", "reabrir", "abre", "abrir", "abierto", "abierta",
            "borra", "borrar", "borrado", "borrada", "borrados", "borradas",
            "elimina", "eliminar", "eliminado", "eliminada", "eliminados", "eliminadas",
            "lista", "listar", "muestra", "mostrar", "ensename", "ensenar",
            // Quantifiers / ordinals
            "todas", "todos", "toda", "todo", "cada",
            "primera", "primero", "primer", "primers",
            // Object nouns (the bulk-target head word)
            "tarea", "tareas", "recordatorio", "recordatorios",
            // Articles
            "las", "los", "el", "la", "un", "una", "unos", "unas",
            // Prepositions / filler
            "de", "del", "a", "en", "con", "sin", "por", "para", "las", "los"
        )
        val tokens = lower.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }
        val content = tokens.filterNot { it in grammarWords }
        return content.joinToString(" ").trim().takeIf { it.isNotEmpty() }
    }

    /** Spanish bulk verb detection. Only shapes this builder fully owns. */
    private fun detectVerb(lower: String): String? {
        return when {
            // "marca ... como completada(s)/hecha(s)" or "completad[oa]s? ... marca"
            Regex("""\bmarca\b.*\b(completad[ao]s?|hech[oa]s?)\b""").containsMatchIn(lower) -> "complete"
            Regex("""\b(completad[ao]s?|hech[oa]s?)\b.*\bmarca\b""").containsMatchIn(lower) -> "complete"
            // "como hecha/hechas" alone implies complete
            Regex("""\bcomo\s+hech[oa]s?\b""").containsMatchIn(lower) -> "complete"
            // reabre/reabrir/abre -> reopen
            Regex("""\b(reabre|reabrir|abre)\b""").containsMatchIn(lower) -> "reopen"
            // borra/borrar/elimina/eliminar -> delete
            Regex("""\b(borra|borrar|borrad[ao]s?|elimina|eliminar|eliminad[oa]s?)\b""").containsMatchIn(lower) -> "delete"
            // lista/muestra/enséñame -> list
            Regex("""\b(lista|listar|muestra|mostrar|ens[eé][ñn]ame|ense[ñn]ar)\b""").containsMatchIn(lower) -> "list"
            else -> null
        }
    }

    private fun deterministicReply(verb: String, fragment: String?): String {
        val scope = fragment?.let { " \"$it\"" } ?: ""
        return when (verb) {
            "complete" -> "Tareas$scope marcadas como completadas."
            "reopen" -> "Tareas$scope reabiertas."
            "delete" -> "Tareas$scope eliminadas."
            else -> "Tareas$scope:"
        }
    }
}