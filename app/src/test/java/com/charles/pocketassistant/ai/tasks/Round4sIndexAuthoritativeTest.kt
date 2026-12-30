package com.charles.pocketassistant.ai.tasks

import com.charles.pocketassistant.data.db.entity.TaskEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Round-4s: index-authoritative resolution + card rendering fix.
 *
 * Device evidence (Dec 23 2026, round 4s): instruction "mark the first R4Zebra
 * task done" over candidates beta,gamma,alpha emitted target
 * {"selector":"T1","text":"R4Zebra alpha"} — wrong pairing (index T1 paired with
 * alpha's title instead of beta's). Executor rejected with "task T1 doesn't match
 * the filter".
 *
 * The fix: parser folds index-shaped selector "T1" to indices and CLEARS the
 * paired text field so executor trusts indices only (index-authoritative).
 *
 * Card fix: ViewModel's bulk_preview action no longer shows model reply in
 * details field; it shows executor summary instead.
 */
class Round4sIndexAuthoritativeTest {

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
    fun indexShapedSelectorFoldedToIndicesIgnoresMismatchedText() {
        // Device 4s failure shape: T1 paired with alpha's title (wrong).
        // Candidate order: T1=beta, T2=gamma, T3=alpha.
        val tasks = listOf(
            task("t1", "R4Zebra beta"),
            task("t2", "R4Zebra gamma"),
            task("t3", "R4Zebra alpha"),
        )
        val candidates = tasks // T1=t1, T2=t2, T3=t3

        val raw = """{"ops":[{"verb":"complete","targets":[{"selector":"T1","text":"R4Zebra alpha"}]}],"reply":"Marking task done."}"""
        val parseResult = BulkTaskPlanParser.parse(raw)
        assertTrue("Plan should be valid", parseResult is PlanResult.Valid)

        val plan = (parseResult as PlanResult.Valid).plan
        assertEquals(1, plan.ops.size)
        val target = plan.ops[0].targets[0]
        
        // Parser must fold "T1" to indices and clear the mismatched text.
        assertEquals(listOf("T1"), target.indices)
        assertEquals("", target.text)
        
        // Executor must resolve T1 (beta) without failing on text mismatch.
        val previewResult = BulkTaskExecutor.preview(plan, tasks, candidates, 1703102400000L, "America/New_York")
        assertTrue("Preview should succeed with index-authoritative resolution", previewResult.isSuccess)
        
        val resolved = previewResult.getOrThrow()
        assertEquals(listOf("t1"), resolved.ops[0].targetIds.sorted())
        assertEquals(1, resolved.totalAffected)
    }

    @Test
    fun indexShapedSelectorWithMatchingTextAlsoCleared() {
        // Even when text matches, parser clears it for consistency (index-authoritative).
        val tasks = listOf(
            task("t1", "R4Zebra beta"),
            task("t2", "R4Zebra gamma"),
            task("t3", "R4Zebra alpha"),
        )
        val candidates = tasks

        val raw = """{"ops":[{"verb":"complete","targets":[{"selector":"T1","text":"R4Zebra beta"}]}],"reply":""}"""
        val parseResult = BulkTaskPlanParser.parse(raw)
        assertTrue("Plan should be valid", parseResult is PlanResult.Valid)

        val plan = (parseResult as PlanResult.Valid).plan
        val target = plan.ops[0].targets[0]
        
        // Text is cleared even when it matches.
        assertEquals(listOf("T1"), target.indices)
        assertEquals("", target.text)
        
        val previewResult = BulkTaskExecutor.preview(plan, tasks, candidates, 1703102400000L, "America/New_York")
        assertTrue("Preview should succeed", previewResult.isSuccess)
        assertEquals(listOf("t1"), previewResult.getOrThrow().ops[0].targetIds.sorted())
    }

    @Test
    fun explicitIndicesArrayPreservedAsIs() {
        // Explicit indices array (not index-shaped selector) is preserved.
        val tasks = listOf(
            task("t1", "R4Zebra beta"),
            task("t2", "R4Zebra gamma"),
            task("t3", "R4Zebra alpha"),
        )
        val candidates = tasks

        val raw = """{"ops":[{"verb":"complete","targets":[{"indices":["T1","T3"]}]}],"reply":""}"""
        val parseResult = BulkTaskPlanParser.parse(raw)
        assertTrue("Plan should be valid", parseResult is PlanResult.Valid)

        val plan = (parseResult as PlanResult.Valid).plan
        val target = plan.ops[0].targets[0]
        
        assertEquals(listOf("T1", "T3"), target.indices)
        assertEquals("", target.text)
        
        val previewResult = BulkTaskExecutor.preview(plan, tasks, candidates, 1703102400000L, "America/New_York")
        assertTrue("Preview should succeed", previewResult.isSuccess)
        assertEquals(listOf("t1", "t3"), previewResult.getOrThrow().ops[0].targetIds.sorted())
    }

    // --- Regression: 4r quantifier behavior unchanged ---

    @Test
    fun regression4rQuantifierAllStillWorks() {
        // Pure text target (no indices) uses 4r quantifier behavior unchanged.
        // The selector "R4Zebra" is a title fragment (not index-shaped), resolved by executor.
        val tasks = listOf(
            task("t1", "R4Zebra beta"),
            task("t2", "R4Zebra gamma"),
            task("t3", "R4Zebra alpha"),
        )

        val raw = """{"ops":[{"verb":"complete","targets":[{"selector":"R4Zebra"}]}],"reply":""}"""
        val parseResult = BulkTaskPlanParser.parse(raw)
        assertTrue("Plan should be valid", parseResult is PlanResult.Valid)

        val plan = (parseResult as PlanResult.Valid).plan
        val target = plan.ops[0].targets[0]
        
        // No indices, selector preserved as title fragment (not folded to indices).
        assertTrue("Indices must be empty for pure text target", target.indices.isEmpty())
        assertEquals("R4Zebra", target.selector)
        assertEquals("", target.text)
        
        val previewResult = BulkTaskExecutor.preview(plan, tasks, tasks, 1703102400000L, "America/New_York")
        assertTrue("Preview should succeed", previewResult.isSuccess)
        assertEquals(3, previewResult.getOrThrow().totalAffected)
    }

    // --- Regression: 4o intersection path unchanged ---

    @Test
    fun regression4oIntersectionIndicesPlusTextStillWorks() {
        // Target with BOTH indices AND text filter resolves by intersection (4o behavior).
        // This is different from index-shaped selector folding: here text is a filter,
        // not a paired title.
        val tasks = listOf(
            task("t1", "R4Zebra beta"),
            task("t2", "R4Zebra gamma"),
            task("t3", "R4Zebra alpha"),
        )
        val candidates = tasks

        val raw = """{"ops":[{"verb":"complete","targets":[{"indices":["T1","T2"],"text":"R4Zebra"}]}],"reply":""}"""
        val parseResult = BulkTaskPlanParser.parse(raw)
        assertTrue("Plan should be valid", parseResult is PlanResult.Valid)

        val plan = (parseResult as PlanResult.Valid).plan
        val target = plan.ops[0].targets[0]
        
        // Explicit indices array with text filter: both preserved.
        assertEquals(listOf("T1", "T2"), target.indices)
        assertEquals("R4Zebra", target.text)
        
        val previewResult = BulkTaskExecutor.preview(plan, tasks, candidates, 1703102400000L, "America/New_York")
        assertTrue("Preview should succeed", previewResult.isSuccess)
        
        // Intersection: T1,T2 both match "R4Zebra", so both resolve.
        val resolved = previewResult.getOrThrow()
        assertEquals(listOf("t1", "t2"), resolved.ops[0].targetIds.sorted())
        assertEquals(2, resolved.totalAffected)
    }

    @Test
    fun regression4oIntersectionEmptyFailsHonestly() {
        // Target with indices AND non-matching text filter: empty intersection fails.
        val tasks = listOf(
            task("t1", "R4Zebra beta"),
            task("t2", "R4Zebra gamma"),
            task("t3", "Other task"),
        )
        val candidates = tasks

        val raw = """{"ops":[{"verb":"complete","targets":[{"indices":["T3"],"text":"R4Zebra"}]}],"reply":""}"""
        val parseResult = BulkTaskPlanParser.parse(raw)
        assertTrue("Plan should be valid", parseResult is PlanResult.Valid)

        val plan = (parseResult as PlanResult.Valid).plan
        val previewResult = BulkTaskExecutor.preview(plan, tasks, candidates, 1703102400000L, "America/New_York")
        assertTrue("Preview must fail when intersection is empty", previewResult.isFailure)
        
        val error = previewResult.exceptionOrNull()?.message ?: ""
        assertTrue("Error should mention mismatch, got: $error", error.contains("doesn't match"))
    }
}