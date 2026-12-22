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
    fun `estimateTokens uses chars divided by 3 for non-digit text`() {
        val short = "hello"
        val long = "a".repeat(300)
        
        assertEquals(2, PromptFactory.estimateTokens(short)) // ceil(5/3) = 2
        assertEquals(100, PromptFactory.estimateTokens(long)) // ceil(300/3) = 100
    }

    @Test
    fun `estimateTokens charges digit runs at least one token per two digits`() {
        // Round-4l honest estimator: dates tokenize badly. "2027-06-20" has
        // digit runs 2027/06/20 = 2+1+1 = 4 tokens plus 2 "-" separators
        // counted as non-digit runs (+1 each) = 6 tokens total.
        assertEquals(6, PromptFactory.estimateTokens("2027-06-20"))
        // Pure digit run of 9 digits: ceil(9/2) = 5.
        assertEquals(5, PromptFactory.estimateTokens("123456789"))
        // Mixed: 3 non-digit chars (ceil 1) + 4 digits (2) = 3.
        assertEquals(3, PromptFactory.estimateTokens("ab1234"))
        // Empty text is zero.
        assertEquals(0, PromptFactory.estimateTokens(""))
    }

    @Test
    fun `estimateTokens never underestimates the old chars-over-3 formula`() {
        // The estimator must err HIGH: on every digit-heavy sample it is >=
        // the old chars/3 formula, so no prompt is ever certified under budget
        // by the new estimator that the old one would have rejected.
        val samples = listOf(
            "2027-06-20",
            "T1 | Pay electric bill | due 2026-12-01 | recurrence none",
            "Task laura-test-001 due 2027-01-15T09:00 annual",
            "1".repeat(100),
            "2027".repeat(50)
        )
        for (s in samples) {
            val old = s.length / 3
            val new = PromptFactory.estimateTokens(s)
            assertTrue(
                "estimator must not underestimate: \"$s\" old=$old new=$new",
                new >= old
            )
        }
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