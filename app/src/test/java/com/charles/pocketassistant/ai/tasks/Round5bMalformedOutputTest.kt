package com.charles.pocketassistant.ai.tasks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Sakura, round 5: the bulk plan parser survived garbage replies but
 * produced English-only failure reasons on the device. These tests pin
 * the exact malformed outputs seen on the Pixel so a regression can never
 * crash the assistant again, and that every failure carries a reason the
 * UI can localize.
 */
class Round5bMalformedOutputTest {

    private val parser = BulkTaskPlanParser

    /** Exact reply the model sent for "marca todas las tareas como completadas". */
    @Test
    fun `leading comma with empty reply is invalid, never a crash`() {
        val result = parser.parse(", {\"reply\":\"\"}")
        assertTrue(result is PlanResult.Invalid)
        val invalid = result as PlanResult.Invalid
        assertTrue("code must be a known code", invalid.code.name.isNotEmpty())
        assertFalse("message must not leak raw model text", invalid.message.contains("reply"))
    }

    /** Exact reply the model sent for the same command (unterminated key). */
    @Test
    fun `unterminated JSON reply is invalid, never a crash`() {
        val result = parser.parse("{\"reply:\"Marc las tareas R de R4Z! Marcando todas! Confirm para procedizar")
        assertTrue(result is PlanResult.Invalid)
        val invalid = result as PlanResult.Invalid
        assertTrue("code must be a known code", invalid.code.name.isNotEmpty())
        assertFalse("message must not leak raw model text", invalid.message.contains("Marc"))
    }

    /** Every Invalid reason exposes a code + message pair (UI localizes the code). */
    @Test
    fun `every invalid reason has a code and a message`() {
        val garbage = listOf(
            "",
            "no json at all",
            "{\"ops\":[]}",
            "[1,2,3]",
            ", {\"reply\":\"\"}"
        )
        for (raw in garbage) {
            val result = parser.parse(raw)
            assertTrue("expected Invalid for: $raw", result is PlanResult.Invalid)
            val invalid = result as PlanResult.Invalid
            assertTrue("code missing for: $raw", invalid.code.name.isNotEmpty())
            assertTrue("message missing for: $raw", invalid.message.isNotBlank())
        }
    }

    /** A well-formed Spanish plan still parses (sanity for the strengthened prompt). */
    @Test
    fun `valid spanish plan parses with keyword target`() {
        val result = parser.parse("""{"reply":"Marcando todas las tareas R4Z como completadas. Confirm para aplicar.","ops":[{"verb":"complete","targets":[{"selector":"","text":"R4Z"}]}]}""")
        assertTrue(result is PlanResult.Valid)
        val plan = (result as PlanResult.Valid).plan
        assertEquals(1, plan.ops.size)
        assertEquals("complete", plan.ops[0].verb)
    }
}