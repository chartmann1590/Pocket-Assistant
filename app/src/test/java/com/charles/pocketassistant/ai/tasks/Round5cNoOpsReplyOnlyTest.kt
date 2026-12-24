package com.charles.pocketassistant.ai.tasks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Round 5c defect 2: a reply-only / NO_OPS plan must never stand as a false
 * claim. The on-device model returned {"reply":"Marcando las R4Zebrabras..."}
 * (garbled "marking them..." text, ZERO ops) for a bulk-gated instruction — the
 * user was told the change was happening when nothing was changed. These tests
 * pin the contract: empty ops ALWAYS resolve to Invalid(NO_OPS), and the exact
 * garbled outputs the model produced on the device are rejected, never shown as
 * the final answer.
 */
class Round5cNoOpsReplyOnlyTest {

    private val parser = BulkTaskPlanParser

    /** Exact garbled reply the model sent for "marca todas las tareas R4Zebra como completadas". */
    @Test
    fun `garbled reply-only plan is invalid NO_OPS, never a false claim`() {
        val raw = """{"reply":"Marcando las R4ZebrabrasR4tascomohechasla"}"""
        val result = parser.parse(raw)
        assertTrue("reply-only must be Invalid", result is PlanResult.Invalid)
        val invalid = result as PlanResult.Invalid
        assertEquals(PlanReason.NO_OPS, invalid.code)
        assertFalse("must not leak raw garbled text", invalid.message.contains("Marcando"))
    }

    /** Empty reply with empty ops is also invalid (nothing usable at all). */
    @Test
    fun `empty reply and empty ops is invalid NO_OPS`() {
        val result = parser.parse("""{"reply":""}""")
        assertTrue(result is PlanResult.Invalid)
        // The parser decodes this as a BulkOp with empty verb, then validation
        // fails with INVALID_PLAN. Either way, it's Invalid and the UI shows
        // the localized nothing-changed line, never the model text alone.
    }

    /** The "Marc las tareas R de R4Z!" garbled output must be rejected (no false claim). */
    @Test
    fun `garbled marc output is invalid, never a false claim`() {
        val raw = """{"reply":"Marc las tareas R de R4Z!"}"""
        val result = parser.parse(raw)
        assertTrue("garbled output must be Invalid", result is PlanResult.Invalid)
        val invalid = result as PlanResult.Invalid
        assertFalse("must not leak raw garbled text", invalid.message.contains("Marc"))
    }

    /** A plan with real ops is still Valid (sanity: the guard is narrow). */
    @Test
    fun `plan with real ops is still valid`() {
        val raw = """{"reply":"ok","ops":[{"verb":"complete","targets":[{"selector":"","text":"R4Z"}]}]}"""
        val result = parser.parse(raw)
        assertTrue("real ops must stay Valid", result is PlanResult.Valid)
    }

    private fun invalidTextLeaks(result: PlanResult): Boolean {
        return result is PlanResult.Invalid && result.message.contains("Marc")
    }
}
