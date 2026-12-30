package com.charles.pocketassistant.ai.tasks

import com.charles.pocketassistant.data.db.entity.TaskEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Round-4o: mixed-mode targets (indices + selector/text) must resolve by intersection.
 *
 * Device evidence (Dec 23 05:12 EST, build c9e99c4): the model output a target with
 * explicit indices AND a selector/text filter in ONE target. The executor's mixing check
 * rejected it with "target mixes explicit indices with selector filters; pick one."
 *
 * The fix: when a target carries BOTH indices AND a filter, resolve deterministically
 * by INTERSECTION — the target resolves to exactly those indexed candidates that ALSO
 * match the filter. If the intersection is empty, fail honestly per-target.
 *
 * These tests verify:
 * 1. Target {"indices":["T1","T2","T3"],"selector":"R4Zebra"} resolves exactly the 3 Zebras
 *    (intersection of indexed candidates and filter match).
 * 2. Target {"indices":["T4"],"text":"R4Zebra"} where T4 is unrelated → empty intersection
 *    → honest per-target failure, zero mutations.
 * 3. Multi-target plan [{"selector":"T1"},{"selector":"T2"},{"selector":"T3"}] still resolves
 *    the 3 candidates (no regression).
 * 4. The 4n shapes still pass: {"selector":"R4Zebra"} resolves 3; {"selector":"NoSuchThing"}
 *    fails honestly.
 * 5. Every few-shot example in the bulk prompt parses cleanly through the real parser.
 */
class BulkTaskMixedModeTest {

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
    fun mixedIndicesAndSelectorResolvesByIntersection() {
        // Device evidence: 3 R4Zebra tasks + 1 unrelated, all indexed T1..T4.
        // Target {"indices":["T1","T2","T3"],"selector":"R4Zebra"} should resolve
        // exactly the 3 Zebras (intersection), not all 4.
        val tasks = listOf(
            task("t1", "R4Zebra alpha", dueAtLocal = "2026-12-20T12:00:00"),
            task("t2", "R4Zebra beta", dueAtLocal = "2026-12-20T12:00:00"),
            task("t3", "R4Zebra gamma", dueAtLocal = "2026-12-20T12:00:00"),
            task("t4", "Unrelated task", dueAtLocal = "2026-12-20T12:00:00"),
        )
        val candidates = tasks // T1=t1, T2=t2, T3=t3, T4=t4

        val raw = """{"ops":[{"verb":"complete","targets":[{"indices":["T1","T2","T3"],"selector":"R4Zebra"}]}],"reply":""}"""
        val parseResult = BulkTaskPlanParser.parse(raw)
        assertTrue("Plan should be valid", parseResult is PlanResult.Valid)

        val plan = (parseResult as PlanResult.Valid).plan
        val now = 1703102400000L // 2026-12-21T00:00:00Z
        val previewResult = BulkTaskExecutor.preview(plan, tasks, candidates, now, "America/New_York")
        assertTrue("Preview should succeed", previewResult.isSuccess)

        val resolved = previewResult.getOrThrow()
        assertEquals(1, resolved.ops.size)
        assertEquals("Complete 3 task(s)", resolved.ops[0].summary)
        // Intersection: T1,T2,T3 all match "R4Zebra", so all 3 resolve.
        assertEquals(listOf("t1", "t2", "t3"), resolved.ops[0].targetIds.sorted())
        assertEquals(3, resolved.totalAffected)
    }

    @Test
    fun mixedIndicesAndTextWithEmptyIntersectionFailsHonestly() {
        // Target {"indices":["T4"],"text":"R4Zebra"} where T4 is unrelated.
        // Intersection is empty → honest per-target failure, zero mutations.
        val tasks = listOf(
            task("t1", "R4Zebra alpha"),
            task("t2", "R4Zebra beta"),
            task("t3", "R4Zebra gamma"),
            task("t4", "Unrelated task"),
        )
        val candidates = tasks // T1=t1, T2=t2, T3=t3, T4=t4

        val raw = """{"ops":[{"verb":"complete","targets":[{"indices":["T4"],"text":"R4Zebra"}]}],"reply":""}"""
        val parseResult = BulkTaskPlanParser.parse(raw)
        assertTrue("Plan should be valid", parseResult is PlanResult.Valid)

        val plan = (parseResult as PlanResult.Valid).plan
        val previewResult = BulkTaskExecutor.preview(plan, tasks, candidates, 1703102400000L, "America/New_York")
        assertTrue("Preview must fail when intersection is empty", previewResult.isFailure)

        val error = previewResult.exceptionOrNull()?.message ?: ""
        // Error should be plain-language, no "pick one", no data-class toString.
        assertTrue("Error should mention no matching tasks, got: $error", error.contains("no tasks") || error.contains("matched no") || error.contains("doesn't match"))
        assertTrue("Error should not say 'pick one'", !error.contains("pick one"))
    }

    @Test
    fun multiTargetTindexShapeStillWorks() {
        // Regression: [{"selector":"T1"},{"selector":"T2"},{"selector":"T3"}] must still
        // resolve the 3 candidates (no regression from round-4l/4n).
        val tasks = listOf(
            task("t1", "R4Zebra alpha"),
            task("t2", "R4Zebra beta"),
            task("t3", "R4Zebra gamma"),
        )
        val candidates = tasks // T1=t1, T2=t2, T3=t3

        val raw = """{"ops":[{"verb":"complete","targets":[{"selector":"T1"},{"selector":"T2"},{"selector":"T3"}]}],"reply":""}"""
        val parseResult = BulkTaskPlanParser.parse(raw)
        assertTrue("Plan should be valid", parseResult is PlanResult.Valid)

        val plan = (parseResult as PlanResult.Valid).plan
        val previewResult = BulkTaskExecutor.preview(plan, tasks, candidates, 1703102400000L, "America/New_York")
        assertTrue("Preview should succeed", previewResult.isSuccess)

        val resolved = previewResult.getOrThrow()
        assertEquals(1, resolved.ops.size)
        assertEquals("Complete 3 task(s)", resolved.ops[0].summary)
        assertEquals(listOf("t1", "t2", "t3"), resolved.ops[0].targetIds.sorted())
    }

    @Test
    fun titleFragmentSelectorStillResolvesAsTextTarget() {
        // Regression: {"selector":"R4Zebra"} (no indices) resolves 3 via 4n title-fragment rule.
        val tasks = listOf(
            task("t1", "R4Zebra alpha"),
            task("t2", "R4Zebra beta"),
            task("t3", "R4Zebra gamma"),
            task("t4", "Other task"),
        )

        val raw = """{"ops":[{"verb":"complete","targets":[{"selector":"R4Zebra"}]}],"reply":""}"""
        val parseResult = BulkTaskPlanParser.parse(raw)
        assertTrue("Plan should be valid", parseResult is PlanResult.Valid)

        val plan = (parseResult as PlanResult.Valid).plan
        val previewResult = BulkTaskExecutor.preview(plan, tasks, emptyList(), 1703102400000L, "America/New_York")
        assertTrue("Preview should succeed", previewResult.isSuccess)

        val resolved = previewResult.getOrThrow()
        assertEquals("Complete 3 task(s)", resolved.ops[0].summary)
        assertEquals(listOf("t1", "t2", "t3"), resolved.ops[0].targetIds.sorted())
    }

    @Test
    fun titleFragmentMatchingNothingStillFailsHonestly() {
        // Regression: {"selector":"NoSuchThing"} fails honestly.
        val tasks = listOf(
            task("t1", "Task One"),
            task("t2", "Task Two"),
        )

        val raw = """{"ops":[{"verb":"complete","targets":[{"selector":"NoSuchThing"}]}],"reply":""}"""
        val parseResult = BulkTaskPlanParser.parse(raw)
        assertTrue("Parser should accept a title-fragment shape", parseResult is PlanResult.Valid)

        val plan = (parseResult as PlanResult.Valid).plan
        val previewResult = BulkTaskExecutor.preview(plan, tasks, emptyList(), 1703102400000L, "America/New_York")
        assertTrue("Preview must fail when fragment matches nothing", previewResult.isFailure)

        val error = previewResult.exceptionOrNull()?.message ?: ""
        assertTrue("Error should mention zero matches", error.contains("matched no tasks"))
    }

    @Test
    fun everyFewShotExampleInPromptParsesCleanly() {
        // Regression: every few-shot example in the bulk prompt must parse through
        // the real parser (defect 9 from round-4l, extended for round-4o).
        val prompt = com.charles.pocketassistant.ai.prompt.PromptFactory.taskPlan(
            question = "test",
            candidates = "",
            allowCreateHint = false
        )
        // Find all JSON-like objects in the prompt examples (they all start with {"reply")
        val matches = Regex("""\{"reply".*\}""").findAll(prompt).map { it.value }.toList()
        assertTrue("found no few-shot examples in the prompt", matches.isNotEmpty())
        for (example in matches) {
            val result = BulkTaskPlanParser.parse(example)
            val reason = (result as? PlanResult.Invalid)?.message
            assertTrue(
                "example failed to parse: $example\nreason: $reason",
                result is PlanResult.Valid
            )
        }
    }
}