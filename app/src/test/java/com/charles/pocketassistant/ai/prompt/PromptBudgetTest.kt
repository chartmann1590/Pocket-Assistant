package com.charles.pocketassistant.ai.prompt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Round-4k: prompt-budget enforcement tests.
 *
 * Verifies token estimation, budget calculation, and selector-first behavior
 * at 228-task scale (the scenario that caused digit-soup failures on Sakura's
 * Pixel 8 Pro).
 */
class PromptBudgetTest {

    @Test
    fun `estimateTokens uses chars divided by 3`() {
        val short = "hello"
        val long = "a".repeat(300)
        
        assertEquals(1, PromptFactory.estimateTokens(short)) // 5/3 = 1
        assertEquals(100, PromptFactory.estimateTokens(long)) // 300/3 = 100
    }

    @Test
    fun `maxPromptTokens reserves 512 output plus 10 percent margin`() {
        val contextWindow = 4096
        val max = PromptFactory.maxPromptTokens(contextWindow)
        
        // 4096 - 512 - 409 = 3175
        assertEquals(3175, max)
    }

    @Test
    fun `maxPromptTokens never returns negative`() {
        val tinyWindow = 100
        val max = PromptFactory.maxPromptTokens(tinyWindow)
        assertTrue(max >= 0)
    }

    @Test
    fun `taskPlan with candidates includes candidate list`() {
        val question = "mark all overdue done"
        val candidates = "T1 | Pay bill | due 2026-12-01 | recurrence none\nT2 | Renew card | due 2026-12-05 | recurrence none"
        
        val prompt = PromptFactory.taskPlan(question, candidates, allowCreateHint = false, includeCandidates = true)
        
        assertTrue(prompt.contains("Candidate list:"))
        assertTrue(prompt.contains("T1 | Pay bill"))
        assertTrue(prompt.contains("T2 | Renew card"))
    }

    @Test
    fun `taskPlan without candidates omits candidate list`() {
        val question = "mark all overdue done"
        val candidates = "T1 | Pay bill | due 2026-12-01 | recurrence none"
        
        val prompt = PromptFactory.taskPlan(question, candidates, allowCreateHint = false, includeCandidates = false)
        
        assertFalse(prompt.contains("Candidate list:"))
        assertFalse(prompt.contains("T1 | Pay bill"))
        assertTrue(prompt.contains("selectors"))
        assertFalse(prompt.contains("T-numbers"))
    }

    @Test
    fun `taskPlan at 228 tasks with candidates is over budget`() {
        // Simulate 228-task candidate list: ~40 chars per line.
        val question = "mark all tasks done"
        val candidates = (1..228).joinToString("\n") { i ->
            "T$i | Task number $i with a somewhat long title | due 2026-12-${(i % 28) + 1} | recurrence none"
        }
        
        val prompt = PromptFactory.taskPlan(question, candidates, allowCreateHint = false, includeCandidates = true)
        val tokens = PromptFactory.estimateTokens(prompt)
        val maxPrompt = PromptFactory.maxPromptTokens(4096)
        
        // The candidate list at 228 tasks should push the prompt over budget.
        assertTrue(
            "Expected over-budget prompt at 228 tasks, got $tokens tokens (max $maxPrompt)",
            tokens > maxPrompt
        )
    }

    @Test
    fun `taskPlan at 228 tasks without candidates fits budget`() {
        val question = "mark all tasks done"
        val candidates = "" // Not used when includeCandidates=false
        val maxPrompt = PromptFactory.maxPromptTokens(4096)
        
        val prompt = PromptFactory.taskPlan(question, candidates, allowCreateHint = false, includeCandidates = false)
        val tokens = PromptFactory.estimateTokens(prompt)
        
        // Selector-only prompt should fit comfortably.
        assertTrue(
            "Expected within-budget prompt, got $tokens tokens (max $maxPrompt)",
            tokens <= maxPrompt
        )
    }

    @Test
    fun `selector-only prompt does not reference T-numbers in rules`() {
        val prompt = PromptFactory.taskPlan(
            question = "shift annual tasks",
            candidates = "",
            allowCreateHint = false,
            includeCandidates = false
        )
        
        // Rules section should explicitly tell the model NOT to use indices.
        val rulesSection = prompt.substringAfter("Rules:").substringBefore("Schema:")
        assertTrue(rulesSection.contains("Do not use indices"))
        assertTrue(rulesSection.contains("selectors"))
        // Should not instruct to use T-numbers.
        assertFalse(rulesSection.contains("Use their T-numbers"))
    }

    @Test
    fun `includeCandidates prompt mentions T-numbers in rules`() {
        val prompt = PromptFactory.taskPlan(
            question = "mark T1 done",
            candidates = "T1 | Pay bill | due 2026-12-01 | recurrence none",
            allowCreateHint = false,
            includeCandidates = true
        )
        
        val rulesSection = prompt.substringAfter("Rules:").substringBefore("Schema:")
        assertTrue(rulesSection.contains("T-numbers"))
    }

    @Test
    fun `budget calculation handles zero context window`() {
        val max = PromptFactory.maxPromptTokens(0)
        assertEquals(0, max)
    }

    @Test
    fun `budget calculation handles small context window`() {
        val contextWindow = 256
        val max = PromptFactory.maxPromptTokens(contextWindow)
        
        // 256 - 512 - 25 = -281, clamped to 0.
        assertEquals(0, max)
    }

    @Test
    fun `budget calculation handles large context window`() {
        val contextWindow = 8192
        val max = PromptFactory.maxPromptTokens(contextWindow)
        
        // 8192 - 512 - 819 = 6861
        assertEquals(6861, max)
    }
}