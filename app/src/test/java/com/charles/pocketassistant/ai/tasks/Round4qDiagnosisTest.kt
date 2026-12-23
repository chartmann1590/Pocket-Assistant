package com.charles.pocketassistant.ai.tasks

import com.charles.pocketassistant.data.db.entity.TaskEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Round-4q item-1 diagnosis: build the exact candidate block the production prompt sends
 * for the device defect seed (3 Zebra candidates among 228 tasks) and inspect it.
 *
 * Device evidence (evidence/r4p-device-2026-12-23.md):
 * - User: "mark all R4Zebra tasks done"
 * - Candidates: 3 (R4Zebra alpha, beta, gamma, all open)
 * - Model output addressed only 2 of 3 (beta and gamma), missing alpha
 * - The failure is coverage of an "all" instruction, not parsing/schema
 *
 * This test builds the candidate block and inspects:
 * 1. Is alpha T1?
 * 2. Is the first candidate line formatted differently (merged with header, truncated, missing index)?
 */
class Round4qDiagnosisTest {

    private fun task(
        id: String,
        title: String,
        details: String? = null,
        isDone: Boolean = false,
        dueAtLocal: String? = null,
    ) = TaskEntity(
        id = id,
        itemId = null,
        title = title,
        details = details,
        dueAt = null,
        isDone = isDone,
        createdAt = 0L,
        recurrence = "NONE",
        timeZone = "America/New_York",
        dueAtLocal = dueAtLocal,
        recurrenceAnchor = null,
        feb29Policy = "FEB_28",
        updatedAt = 0L,
    )

    @Test
    fun diagnosisInspectCandidateBlockForDeviceSeed() {
        // Build the exact candidate block: 3 R4Zebra tasks among a larger set.
        // The prefilter sorts by keyword hits (descending) then by id, capped at 60.
        // For "mark all R4Zebra tasks done", the keyword is "r4zebra" (stopwords removed).
        // All 3 Zebra tasks match, so they appear first in the candidate list.
        
        val tasks = mutableListOf<TaskEntity>()
        
        // Add 225 filler tasks (to simulate the 228-task baseline).
        for (i in 1..225) {
            tasks += task(
                id = "filler-$i",
                title = "Filler task $i",
                dueAtLocal = "2026-12-${(i % 28) + 1}T12:00:00"
            )
        }
        
        // Add the 3 R4Zebra tasks (alpha, beta, gamma), all open.
        tasks += task(
            id = "zebra-alpha",
            title = "R4Zebra alpha",
            dueAtLocal = "2026-12-23T12:00:00"
        )
        tasks += task(
            id = "zebra-beta",
            title = "R4Zebra beta",
            dueAtLocal = "2026-12-24T12:00:00"
        )
        tasks += task(
            id = "zebra-gamma",
            title = "R4Zebra gamma",
            dueAtLocal = "2026-12-25T12:00:00"
        )
        
        // Prefilter with keyword "r4zebra" (lowercased, stopwords removed).
        val keyword = "r4zebra"
        val candidates = TaskSelectorEvaluator.prefilter(tasks, keyword, cap = 60)
        
        // Render the candidate block exactly as the prompt does.
        val candidateBlock = TaskSelectorEvaluator.renderCandidates(candidates)
        
        // Inspect the block.
        println("=== DIAGNOSIS: Candidate block for device seed ===")
        println(candidateBlock)
        println("=== End of candidate block ===")
        
        // Check 1: Is alpha T1?
        val lines = candidateBlock.split("\n")
        assertEquals("Candidate block should have 3 lines (one per Zebra task)", 3, lines.size)
        
        val firstLine = lines[0]
        println("\nFirst line: $firstLine")
        
        // Check if alpha appears as T1.
        val alphaIsFirst = firstLine.contains("R4Zebra alpha") && firstLine.startsWith("T1")
        println("Is alpha T1? $alphaIsFirst")
        
        // Check 2: Is the first candidate line formatted differently?
        // Look for: merged with header, truncated, missing index.
        val hasT1Prefix = firstLine.startsWith("T1 ")
        val hasProperFormat = firstLine.matches(Regex("T\\d+ \\| .+ \\| due .+ \\| recurrence .+"))
        
        println("First line has T1 prefix? $hasT1Prefix")
        println("First line has proper format? $hasProperFormat")
        
        // Check if the block is clean (no formatting anomalies).
        val allLinesProper = lines.all { line ->
            line.matches(Regex("T\\d+ \\| .+ \\| due .+ \\| recurrence .+"))
        }
        
        println("All lines have proper format? $allLinesProper")
        
        // Record findings.
        assertTrue("Candidate block should be clean (no formatting anomalies)", allLinesProper)
        
        // The diagnosis: if the block is clean, the fix is items 2+3 (executor-side safeguard + prompt).
        // If the block is dirty (e.g., alpha merged with header, missing index), that's the root cause.
        
        println("\n=== DIAGNOSIS FINDINGS ===")
        println("Candidate block is clean: $allLinesProper")
        println("Alpha is T1: $alphaIsFirst")
        println("All Zebras present: ${lines.count { it.contains("R4Zebra") }} of 3")
        
        if (allLinesProper && candidates.size == 3) {
            println("\nCONCLUSION: The candidate block is clean. The failure is in the model's")
            println("coverage of an 'all' instruction (it addressed only 2 of 3 candidates).")
            println("The fix is items 2+3: executor-side safeguard + prompt teaching ONE text target.")
        }
    }
}