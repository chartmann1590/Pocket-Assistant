package com.charles.pocketassistant.ai.tasks

import com.charles.pocketassistant.data.db.entity.TaskEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Round-4p: recurrence="none" must normalize away before mixing validation.
 *
 * Device evidence (Dec 23 10:05 EST, build 0254028): the model output a target
 * `{"selector":"T1","recurrence":"none"}` which normalizes to `indices=["T1"]`
 * + `recurrence="none"`. The executor's mixing check (BulkTaskExecutor.kt:160-166)
 * rejected it with "target mixes explicit indices with a recurrence filter; pick one."
 * even though "none" means NO recurrence filter — it's just a default the model pads
 * targets with.
 *
 * The fix: normalize recurrence="none" away during target normalization BEFORE any
 * mixing validation, so `{"selector":"T1","recurrence":"none"}` becomes a plain
 * T-index target. Genuine recurrence filters ("annual", "any") still resolve by
 * intersection when combined with indices.
 *
 * These tests verify:
 * 1. Device's exact target `{"selector":"T1","recurrence":"none"}` in a 3-target
 *    T-index plan resolves exactly the 3 R4Zebra candidates.
 * 2. `{"indices":["T1","T2","T3"],"recurrence":"none"}` resolves the same 3.
 * 3. `{"indices":["T1","T2","T3"],"recurrence":"yearly"}` where Zebras are
 *    non-recurring → empty intersection → honest per-target failure, zero mutations.
 * 4. `{"indices":["T1","T2","T3"],"recurrence":"annual"}` where T3 IS annual →
 *    resolves only T3.
 * 5. Filter-only recurrence target (no indices) still works as before (no regression).
 * 6. Existing 4n/4o shapes still pass.
 * 7. Every few-shot example in the bulk prompt parses cleanly.
 */
class BulkTaskRecurrenceNoneNormalizationTest {

    private fun task(
        id: String,
        title: String,
        details: String? = null,
        isDone: Boolean = false,
        dueAtLocal: String? = null,
        recurrence: String = "NONE",
    ) = TaskEntity(
        id = id,
        itemId = null,
        title = title,
        details = details,
        dueAt = null,
        isDone = isDone,
        createdAt = 0L,
        recurrence = recurrence,
        timeZone = "America/New_York",
        dueAtLocal = dueAtLocal,
        recurrenceAnchor = null,
        feb29Policy = "FEB_28",
        updatedAt = 0L,
    )

    @Test
    fun deviceExactTargetWithNoneRecurrenceResolves() {
        // Device evidence: 3 R4Zebra tasks indexed T1..T3, model outputs
        // [{"selector":"T1","recurrence":"none"},{"selector":"T2","recurrence":"none"},{"selector":"T3","recurrence":"none"}]
        // which normalizes to indices=["T1"]+recurrence="none", etc.
        // The fix must resolve all 3 without rejection.
        val tasks = listOf(
            task("t1", "R4Zebra alpha", dueAtLocal = "2026-12-20T12:00:00"),
            task("t2", "R4Zebra beta", dueAtLocal = "2026-12-20T12:00:00"),
            task("t3", "R4Zebra gamma", dueAtLocal = "2026-12-20T12:00:00"),
        )
        val candidates = tasks

        val raw = """{"reply":"Marking 3 R4Zebra tasks done.","ops":[{"verb":"complete","targets":[{"selector":"T1","recurrence":"none"},{"selector":"T2","recurrence":"none"},{"selector":"T3","recurrence":"none"}]}]}"""
        val parseResult = BulkTaskPlanParser.parse(raw)
        assertTrue("Plan should be valid", parseResult is PlanResult.Valid)

        val plan = (parseResult as PlanResult.Valid).plan
        val now = 1703102400000L // 2026-12-21T00:00:00Z
        val previewResult = BulkTaskExecutor.preview(plan, tasks, candidates, now, "America/New_York")
        assertTrue("Preview should succeed", previewResult.isSuccess)

        val resolved = previewResult.getOrThrow()
        assertEquals(1, resolved.ops.size)
        assertEquals("Complete 3 task(s)", resolved.ops[0].summary)
        assertEquals(listOf("t1", "t2", "t3"), resolved.ops[0].targetIds.sorted())
        assertEquals(3, resolved.totalAffected)
    }

    @Test
    fun indicesWithNoneRecurrenceResolves() {
        // Target {"indices":["T1","T2","T3"],"recurrence":"none"} should resolve
        // all 3 (recurrence="none" normalizes away).
        val tasks = listOf(
            task("t1", "R4Zebra alpha"),
            task("t2", "R4Zebra beta"),
            task("t3", "R4Zebra gamma"),
        )
        val candidates = tasks

        val raw = """{"ops":[{"verb":"complete","targets":[{"indices":["T1","T2","T3"],"recurrence":"none"}]}],"reply":""}"""
        val parseResult = BulkTaskPlanParser.parse(raw)
        assertTrue("Plan should be valid", parseResult is PlanResult.Valid)

        val plan = (parseResult as PlanResult.Valid).plan
        val previewResult = BulkTaskExecutor.preview(plan, tasks, candidates, 1703102400000L, "America/New_York")
        assertTrue("Preview should succeed", previewResult.isSuccess)

        val resolved = previewResult.getOrThrow()
        assertEquals("Complete 3 task(s)", resolved.ops[0].summary)
        assertEquals(listOf("t1", "t2", "t3"), resolved.ops[0].targetIds.sorted())
    }

    @Test
    fun indicesWithGenuineRecurrenceFilterEmptyIntersectionFails() {
        // Target {"indices":["T1","T2","T3"],"recurrence":"annual"} where all
        // Zebras are non-recurring → empty intersection → honest failure.
        val tasks = listOf(
            task("t1", "R4Zebra alpha", recurrence = "NONE"),
            task("t2", "R4Zebra beta", recurrence = "NONE"),
            task("t3", "R4Zebra gamma", recurrence = "NONE"),
        )
        val candidates = tasks

        val raw = """{"ops":[{"verb":"complete","targets":[{"indices":["T1","T2","T3"],"recurrence":"annual"}]}],"reply":""}"""
        val parseResult = BulkTaskPlanParser.parse(raw)
        assertTrue("Plan should be valid", parseResult is PlanResult.Valid)

        val plan = (parseResult as PlanResult.Valid).plan
        val previewResult = BulkTaskExecutor.preview(plan, tasks, candidates, 1703102400000L, "America/New_York")
        assertTrue("Preview must fail when intersection is empty", previewResult.isFailure)

        val error = previewResult.exceptionOrNull()?.message ?: ""
        assertTrue("Error should mention no matching tasks, got: $error", 
            error.contains("no tasks") || error.contains("matched no") || error.contains("doesn't match"))
        assertTrue("Error should not say 'pick one'", !error.contains("pick one"))
    }

    @Test
    fun indicesWithGenuineRecurrenceFilterResolvesIntersection() {
        // Target {"indices":["T1","T2","T3"],"recurrence":"annual"} where T3 IS
        // annual → resolves only T3 (intersection).
        val tasks = listOf(
            task("t1", "R4Zebra alpha", recurrence = "NONE"),
            task("t2", "R4Zebra beta", recurrence = "NONE"),
            task("t3", "R4Zebra gamma", recurrence = "ANNUAL"),
        )
        val candidates = tasks

        val raw = """{"ops":[{"verb":"complete","targets":[{"indices":["T1","T2","T3"],"recurrence":"annual"}]}],"reply":""}"""
        val parseResult = BulkTaskPlanParser.parse(raw)
        assertTrue("Plan should be valid", parseResult is PlanResult.Valid)

        val plan = (parseResult as PlanResult.Valid).plan
        val previewResult = BulkTaskExecutor.preview(plan, tasks, candidates, 1703102400000L, "America/New_York")
        assertTrue("Preview should succeed", previewResult.isSuccess)

        val resolved = previewResult.getOrThrow()
        assertEquals("Complete 1 task(s)", resolved.ops[0].summary)
        assertEquals(listOf("t3"), resolved.ops[0].targetIds)
    }

    @Test
    fun filterOnlyRecurrenceTargetStillWorks() {
        // Regression: {"recurrence":"annual"} (no indices) still resolves annual
        // tasks (no regression from round-4o/4p).
        val tasks = listOf(
            task("t1", "Annual event 1", recurrence = "ANNUAL"),
            task("t2", "Annual event 2", recurrence = "ANNUAL"),
            task("t3", "One-off task", recurrence = "NONE"),
        )

        val raw = """{"ops":[{"verb":"complete","targets":[{"recurrence":"annual"}]}],"reply":""}"""
        val parseResult = BulkTaskPlanParser.parse(raw)
        assertTrue("Plan should be valid", parseResult is PlanResult.Valid)

        val plan = (parseResult as PlanResult.Valid).plan
        val previewResult = BulkTaskExecutor.preview(plan, tasks, emptyList(), 1703102400000L, "America/New_York")
        assertTrue("Preview should succeed", previewResult.isSuccess)

        val resolved = previewResult.getOrThrow()
        assertEquals("Complete 2 task(s)", resolved.ops[0].summary)
        assertEquals(listOf("t1", "t2"), resolved.ops[0].targetIds.sorted())
    }

    @Test
    fun multiTargetTindexWithNoneRecurrenceStillWorks() {
        // Regression: [{"selector":"T1","recurrence":"none"},{"selector":"T2","recurrence":"none"},{"selector":"T3","recurrence":"none"}]
        // must still resolve the 3 candidates (no regression from round-4l/4n/4o).
        val tasks = listOf(
            task("t1", "R4Zebra alpha"),
            task("t2", "R4Zebra beta"),
            task("t3", "R4Zebra gamma"),
        )
        val candidates = tasks

        val raw = """{"ops":[{"verb":"complete","targets":[{"selector":"T1","recurrence":"none"},{"selector":"T2","recurrence":"none"},{"selector":"T3","recurrence":"none"}]}],"reply":""}"""
        val parseResult = BulkTaskPlanParser.parse(raw)
        assertTrue("Plan should be valid", parseResult is PlanResult.Valid)

        val plan = (parseResult as PlanResult.Valid).plan
        val previewResult = BulkTaskExecutor.preview(plan, tasks, candidates, 1703102400000L, "America/New_York")
        assertTrue("Preview should succeed", previewResult.isSuccess)

        val resolved = previewResult.getOrThrow()
        assertEquals("Complete 3 task(s)", resolved.ops[0].summary)
        assertEquals(listOf("t1", "t2", "t3"), resolved.ops[0].targetIds.sorted())
    }

    @Test
    fun existing4nShapesStillPass() {
        // Regression: 4n shapes still work.
        val tasks = listOf(
            task("t1", "R4Zebra alpha"),
            task("t2", "R4Zebra beta"),
            task("t3", "R4Zebra gamma"),
            task("t4", "Other task"),
        )

        // {"selector":"R4Zebra"} resolves 3 via title-fragment rule.
        val raw1 = """{"ops":[{"verb":"complete","targets":[{"selector":"R4Zebra"}]}],"reply":""}"""
        val parseResult1 = BulkTaskPlanParser.parse(raw1)
        assertTrue("Plan should be valid", parseResult1 is PlanResult.Valid)
        val plan1 = (parseResult1 as PlanResult.Valid).plan
        val previewResult1 = BulkTaskExecutor.preview(plan1, tasks, emptyList(), 1703102400000L, "America/New_York")
        assertTrue("Preview should succeed", previewResult1.isSuccess)
        val resolved1 = previewResult1.getOrThrow()
        assertEquals("Complete 3 task(s)", resolved1.ops[0].summary)

        // {"selector":"NoSuchThing"} fails honestly.
        val raw2 = """{"ops":[{"verb":"complete","targets":[{"selector":"NoSuchThing"}]}],"reply":""}"""
        val parseResult2 = BulkTaskPlanParser.parse(raw2)
        assertTrue("Parser should accept a title-fragment shape", parseResult2 is PlanResult.Valid)
        val plan2 = (parseResult2 as PlanResult.Valid).plan
        val previewResult2 = BulkTaskExecutor.preview(plan2, tasks, emptyList(), 1703102400000L, "America/New_York")
        assertTrue("Preview must fail when fragment matches nothing", previewResult2.isFailure)
    }

    @Test
    fun everyFewShotExampleInPromptParsesCleanly() {
        // Regression: every few-shot example in the bulk prompt must parse through
        // the real parser (defect 9 from round-4l, extended for round-4p).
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