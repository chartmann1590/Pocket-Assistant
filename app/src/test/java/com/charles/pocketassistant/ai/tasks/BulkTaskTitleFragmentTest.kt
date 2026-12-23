package com.charles.pocketassistant.ai.tasks

import com.charles.pocketassistant.data.db.entity.TaskEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Round-4n: title fragments in the selector field must resolve as text targets.
 *
 * Device evidence: the model put "R4Zebra" in the selector field instead of using
 * {"text": "R4Zebra"} or a T-index. The parser used to reject it with "I couldn't work
 * out which tasks \"R4Zebra\" refers to" even though 3 tasks with that fragment existed.
 *
 * These tests verify:
 * 1. A non-empty selector that is not a keyword, not a T-index, and not a date is treated
 *    as a text target and resolves against real tasks with identical matching semantics
 *    as the explicit text field (case+accent-insensitive substring of title/details).
 * 2. T-index selectors still fold into indices as before (no regression).
 * 3. A selector text fragment that matches NO tasks fails honestly at resolution time.
 * 4. When both a title-fragment selector and a text field are present, text wins.
 * 5. When both a valid T-index selector and text are present, the text cross-check applies
 *    (existing precedence from round-4l).
 */
class BulkTaskTitleFragmentTest {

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
    fun titleFragmentSelectorResolvesAsTextTarget() {
        // Device evidence: 3 R4Zebra tasks exist, model output {"selector":"R4Zebra"}.
        val tasks = listOf(
            task("t1", "R4Zebra alpha", dueAtLocal = "2026-12-20T12:00:00"),
            task("t2", "R4Zebra beta", dueAtLocal = "2026-12-20T12:00:00"),
            task("t3", "R4Zebra gamma", dueAtLocal = "2026-12-20T12:00:00"),
            task("t4", "Other task", dueAtLocal = "2026-12-20T12:00:00"),
        )

        val raw = """{"ops":[{"verb":"complete","targets":[{"selector":"R4Zebra"}]}],"reply":""}"""
        val parseResult = BulkTaskPlanParser.parse(raw)
        assertTrue("Plan should be valid after title-fragment fix", parseResult is PlanResult.Valid)

        val plan = (parseResult as PlanResult.Valid).plan
        val now = 1703102400000L // 2026-12-21T00:00:00Z
        val previewResult = BulkTaskExecutor.preview(plan, tasks, emptyList(), now, "America/New_York")
        assertTrue("Preview should succeed", previewResult.isSuccess)

        val resolved = previewResult.getOrThrow()
        assertEquals(1, resolved.ops.size)
        assertEquals("Complete 3 task(s)", resolved.ops[0].summary)
        assertEquals(listOf("t1", "t2", "t3"), resolved.ops[0].targetIds.sorted())
        assertEquals(3, resolved.totalAffected)
    }

    @Test
    fun titleFragmentIsCaseAndAccentInsensitive() {
        val tasks = listOf(
            task("t1", "Café Meeting", details = "Discuss naïve approach"),
            task("t2", "CAFÉ Review"),
            task("t3", "Tea Time"),
        )

        val raw = """{"ops":[{"verb":"complete","targets":[{"selector":"cafe"}]}],"reply":""}"""
        val parseResult = BulkTaskPlanParser.parse(raw)
        assertTrue(parseResult is PlanResult.Valid)

        val plan = (parseResult as PlanResult.Valid).plan
        val previewResult = BulkTaskExecutor.preview(plan, tasks, emptyList(), 1703102400000L, "America/New_York")
        assertTrue(previewResult.isSuccess)

        val resolved = previewResult.getOrThrow()
        // "cafe" matches "Café" (case+accent-insensitive), so t1 and t2 match.
        assertEquals(listOf("t1", "t2"), resolved.ops[0].targetIds.sorted())
    }

    @Test
    fun titleFragmentMatchesDetailsToo() {
        val tasks = listOf(
            task("t1", "Task One", details = "This mentions zebra stripes"),
            task("t2", "Zebra Task"),
            task("t3", "Task Three"),
        )

        val raw = """{"ops":[{"verb":"complete","targets":[{"selector":"zebra"}]}],"reply":""}"""
        val parseResult = BulkTaskPlanParser.parse(raw)
        assertTrue(parseResult is PlanResult.Valid)

        val plan = (parseResult as PlanResult.Valid).plan
        val previewResult = BulkTaskExecutor.preview(plan, tasks, emptyList(), 1703102400000L, "America/New_York")
        assertTrue(previewResult.isSuccess)

        val resolved = previewResult.getOrThrow()
        // Both title and details match.
        assertEquals(listOf("t1", "t2"), resolved.ops[0].targetIds.sorted())
    }

    @Test
    fun tindexSelectorStillFoldsIntoIndices() {
        // Regression: T-index selectors must still fold into indices.
        val tasks = listOf(
            task("t1", "First"),
            task("t2", "Second"),
            task("t3", "Third"),
        )
        val candidates = listOf(tasks[1], tasks[2]) // T1=t2, T2=t3 in the offered list

        val raw = """{"ops":[{"verb":"complete","targets":[{"selector":"T2"}]}],"reply":""}"""
        val parseResult = BulkTaskPlanParser.parse(raw)
        assertTrue(parseResult is PlanResult.Valid)

        val plan = (parseResult as PlanResult.Valid).plan
        val target = plan.ops[0].targets[0]
        assertEquals(listOf("T2"), target.indices)
        assertEquals("", target.selector) // normalized away

        val previewResult = BulkTaskExecutor.preview(plan, tasks, candidates, 1703102400000L, "America/New_York")
        assertTrue(previewResult.isSuccess)
        val resolved = previewResult.getOrThrow()
        // T2 refers to the second candidate, which is tasks[2] = "t3".
        assertEquals(listOf("t3"), resolved.ops[0].targetIds)
    }

    @Test
    fun titleFragmentMatchingNothingFailsHonestly() {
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
    fun textFieldWinsOverTitleFragmentSelector() {
        // Round-4n precedence: when both a title-fragment selector and a text field
        // are present, text wins and the fragment is ignored.
        val tasks = listOf(
            task("t1", "R4Zebra alpha"),
            task("t2", "Other task with cafe"),
            task("t3", "Café Review"),
        )

        val raw = """{"ops":[{"verb":"complete","targets":[{"selector":"R4Zebra","text":"cafe"}]}],"reply":""}"""
        val parseResult = BulkTaskPlanParser.parse(raw)
        assertTrue(parseResult is PlanResult.Valid)

        val plan = (parseResult as PlanResult.Valid).plan
        val previewResult = BulkTaskExecutor.preview(plan, tasks, emptyList(), 1703102400000L, "America/New_York")
        assertTrue(previewResult.isSuccess)

        val resolved = previewResult.getOrThrow()
        // text "cafe" wins; selector "R4Zebra" is ignored when text is present.
        assertEquals(listOf("t2", "t3"), resolved.ops[0].targetIds.sorted())
    }

    @Test
    fun round4sIndexShapedSelectorWithTextResolvesByIndex() {
        // Round-4s: index-authoritative resolution. When an index-shaped selector
        // ("T1") is folded to indices, text is CLEARED. Even if the model paired
        // T1 with "Second" (which doesn't match T1's actual title "First"), the
        // executor resolves T1 by index only. This fixes device 4s failure where
        // T1 was paired with the wrong title and the plan failed unnecessarily.
        val tasks = listOf(
            task("t1", "First"),
            task("t2", "Second task"),
            task("t3", "Third task"),
        )
        val candidates = listOf(tasks[0], tasks[1]) // T1=t1, T2=t2

        val raw = """{"ops":[{"verb":"complete","targets":[{"selector":"T1","text":"Second"}]}],"reply":""}"""
        val parseResult = BulkTaskPlanParser.parse(raw)
        assertTrue(parseResult is PlanResult.Valid)

        val plan = (parseResult as PlanResult.Valid).plan
        val target = plan.ops[0].targets[0]
        
        // Verify text was cleared.
        assertEquals(listOf("T1"), target.indices)
        assertEquals("", target.text)
        
        val previewResult = BulkTaskExecutor.preview(plan, tasks, candidates, 1703102400000L, "America/New_York")
        // Preview succeeds because indices resolve authoritatively (no text mismatch check).
        assertTrue("Preview should succeed with index-authoritative resolution", previewResult.isSuccess)
        
        val resolved = previewResult.getOrThrow()
        assertEquals(listOf("t1"), resolved.ops[0].targetIds.sorted())
    }

    @Test
    fun selectorKeywordsStillWorkAsBefore() {
        // Regression: "open", "done", "overdue", etc. must still work as selector keywords.
        val tasks = listOf(
            task("t1", "Open task", isDone = false),
            task("t2", "Done task", isDone = true),
            task("t3", "Another open task", isDone = false),
        )

        val raw = """{"ops":[{"verb":"complete","targets":[{"selector":"open"}]}],"reply":""}"""
        val parseResult = BulkTaskPlanParser.parse(raw)
        assertTrue(parseResult is PlanResult.Valid)

        val plan = (parseResult as PlanResult.Valid).plan
        val previewResult = BulkTaskExecutor.preview(plan, tasks, emptyList(), 1703102400000L, "America/New_York")
        assertTrue(previewResult.isSuccess)

        val resolved = previewResult.getOrThrow()
        assertEquals(listOf("t1", "t3"), resolved.ops[0].targetIds.sorted())
    }

    @Test
    fun dateSelectorsStillWorkAsBefore() {
        // Regression: date and date-window selectors must still work.
        val tasks = listOf(
            task("t1", "Task One", dueAtLocal = "2027-01-15T10:00:00"),
            task("t2", "Task Two", dueAtLocal = "2027-06-20T10:00:00"),
            task("t3", "Task Three", dueAtLocal = "2027-01-15T14:00:00"),
        )

        val raw = """{"ops":[{"verb":"complete","targets":[{"selector":"2027-01-15"}]}],"reply":""}"""
        val parseResult = BulkTaskPlanParser.parse(raw)
        assertTrue(parseResult is PlanResult.Valid)

        val plan = (parseResult as PlanResult.Valid).plan
        val previewResult = BulkTaskExecutor.preview(plan, tasks, emptyList(), 1703102400000L, "America/New_York")
        assertTrue(previewResult.isSuccess)

        val resolved = previewResult.getOrThrow()
        assertEquals(listOf("t1", "t3"), resolved.ops[0].targetIds.sorted())
    }
}