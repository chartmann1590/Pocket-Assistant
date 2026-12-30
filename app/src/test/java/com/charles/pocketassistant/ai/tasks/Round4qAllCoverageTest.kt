package com.charles.pocketassistant.ai.tasks

import com.charles.pocketassistant.data.db.entity.TaskEntity
import org.junit.Assert.*
import org.junit.Test

/**
 * Round 4q: executor-side "all" coverage safeguard tests.
 *
 * When the user says "all X tasks", the model sometimes addresses only a subset
 * of the matching candidates. The executor expands to ALL matching candidates.
 *
 * Test cases:
 *  1. Device-shaped plan over 3-Zebra set resolves all 3 after safeguard
 *  2. Non-"all" resolves exactly 2 (no expansion)
 *  3. Expansion skips done tasks for complete ops
 *  4. Never invents tasks (only adds real candidates)
 */
class Round4qAllCoverageTest {

    private val now = 1703328000000L // 2023-12-23T12:00:00Z

    private fun task(id: String, title: String, isDone: Boolean = false, dueAtLocal: String? = null): TaskEntity {
        return TaskEntity(
            id = id,
            itemId = null,
            title = title,
            details = null,
            dueAt = null,
            isDone = isDone,
            createdAt = now,
            dueAtLocal = dueAtLocal
        )
    }

    @Test
    fun `device-shaped plan resolves all 3 Zebras after safeguard`() {
        // Device seed: 3 R4Zebra tasks, model only addressed 2 (beta, gamma), skipped alpha (T1).
        val candidates = listOf(
            task("t1", "R4Zebra alpha", isDone = false),
            task("t2", "R4Zebra beta", isDone = false),
            task("t3", "R4Zebra gamma", isDone = false)
        )
        val allTasks = candidates

        // Model output: only T2 and T3 (skipped T1)
        val plan = BulkTaskPlan(
            reply = "Marking 2 R4Zebra tasks done.",
            ops = listOf(
                BulkOp(
                    verb = "complete",
                    targets = listOf(
                        Selector(indices = listOf("T2", "T3"))
                    )
                )
            )
        )

        val result = BulkTaskExecutor.preview(
            plan = plan,
            allTasks = allTasks,
            candidates = candidates,
            nowMillis = now,
            defaultZone = "UTC",
            userInstruction = "mark all R4Zebra tasks done"
        )

        assertTrue(result.isSuccess)
        val resolvedPlan = result.getOrThrow()
        assertEquals(1, resolvedPlan.ops.size)
        val op = resolvedPlan.ops[0]
        
        // Safeguard should have expanded to all 3 Zebras
        assertEquals(3, op.targetIds.size)
        assertTrue(op.targetIds.contains("t1"))
        assertTrue(op.targetIds.contains("t2"))
        assertTrue(op.targetIds.contains("t3"))
        
        assertEquals("Complete 3 task(s)", op.summary)
    }

    @Test
    fun `non-all instruction resolves exactly 2 (no expansion)`() {
        val candidates = listOf(
            task("t1", "R4Zebra alpha", isDone = false),
            task("t2", "R4Zebra beta", isDone = false),
            task("t3", "R4Zebra gamma", isDone = false)
        )
        val allTasks = candidates

        // Model output: only T2 and T3
        val plan = BulkTaskPlan(
            reply = "Marking 2 tasks done.",
            ops = listOf(
                BulkOp(
                    verb = "complete",
                    targets = listOf(
                        Selector(indices = listOf("T2", "T3"))
                    )
                )
            )
        )

        val result = BulkTaskExecutor.preview(
            plan = plan,
            allTasks = allTasks,
            candidates = candidates,
            nowMillis = now,
            defaultZone = "UTC",
            userInstruction = "mark R4Zebra tasks done" // no "all"
        )

        assertTrue(result.isSuccess)
        val resolvedPlan = result.getOrThrow()
        assertEquals(1, resolvedPlan.ops.size)
        val op = resolvedPlan.ops[0]
        
        // No expansion: should resolve exactly 2
        assertEquals(2, op.targetIds.size)
        assertFalse(op.targetIds.contains("t1"))
        assertTrue(op.targetIds.contains("t2"))
        assertTrue(op.targetIds.contains("t3"))
        
        assertEquals("Complete 2 task(s)", op.summary)
    }

    @Test
    fun `expansion skips done tasks for complete ops`() {
        val candidates = listOf(
            task("t1", "R4Zebra alpha", isDone = false),
            task("t2", "R4Zebra beta", isDone = true), // already done
            task("t3", "R4Zebra gamma", isDone = false)
        )
        val allTasks = candidates

        // Model output: only T1 (missed T3, but T2 is already done)
        val plan = BulkTaskPlan(
            reply = "Marking 1 task done.",
            ops = listOf(
                BulkOp(
                    verb = "complete",
                    targets = listOf(
                        Selector(indices = listOf("T1"))
                    )
                )
            )
        )

        val result = BulkTaskExecutor.preview(
            plan = plan,
            allTasks = allTasks,
            candidates = candidates,
            nowMillis = now,
            defaultZone = "UTC",
            userInstruction = "mark all R4Zebra tasks done"
        )

        assertTrue(result.isSuccess)
        val resolvedPlan = result.getOrThrow()
        assertEquals(1, resolvedPlan.ops.size)
        val op = resolvedPlan.ops[0]
        
        // Expansion adds T3 but skips T2 (already done)
        assertEquals(2, op.targetIds.size)
        assertTrue(op.targetIds.contains("t1"))
        assertTrue(op.targetIds.contains("t3"))
        assertFalse(op.targetIds.contains("t2"))
        
        assertEquals("Complete 2 task(s)", op.summary)
    }

    @Test
    fun `never invents tasks (only adds real candidates)`() {
        val candidates = listOf(
            task("t1", "R4Zebra alpha", isDone = false),
            task("t2", "R4Zebra beta", isDone = false)
        )
        val allTasks = candidates

        // Model output: only T1
        val plan = BulkTaskPlan(
            reply = "Marking 1 task done.",
            ops = listOf(
                BulkOp(
                    verb = "complete",
                    targets = listOf(
                        Selector(indices = listOf("T1"))
                    )
                )
            )
        )

        val result = BulkTaskExecutor.preview(
            plan = plan,
            allTasks = allTasks,
            candidates = candidates,
            nowMillis = now,
            defaultZone = "UTC",
            userInstruction = "mark all R4Zebra tasks done"
        )

        assertTrue(result.isSuccess)
        val resolvedPlan = result.getOrThrow()
        assertEquals(1, resolvedPlan.ops.size)
        val op = resolvedPlan.ops[0]
        
        // Expansion adds T2 (real candidate), never invents new tasks
        assertEquals(2, op.targetIds.size)
        assertTrue(op.targetIds.contains("t1"))
        assertTrue(op.targetIds.contains("t2"))
        
        // All target IDs should be in the candidate list
        val candidateIds = candidates.map { it.id }.toSet()
        assertTrue(op.targetIds.all { it in candidateIds })
    }

    @Test
    fun `reopen expansion skips open tasks`() {
        val candidates = listOf(
            task("t1", "R4Zebra alpha", isDone = true),
            task("t2", "R4Zebra beta", isDone = false), // open, should not be reopened
            task("t3", "R4Zebra gamma", isDone = true)
        )
        val allTasks = candidates

        // Model output: only T1 (missed T3)
        val plan = BulkTaskPlan(
            reply = "Reopening 1 task.",
            ops = listOf(
                BulkOp(
                    verb = "reopen",
                    targets = listOf(
                        Selector(indices = listOf("T1"))
                    )
                )
            )
        )

        val result = BulkTaskExecutor.preview(
            plan = plan,
            allTasks = allTasks,
            candidates = candidates,
            nowMillis = now,
            defaultZone = "UTC",
            userInstruction = "reopen all R4Zebra tasks"
        )

        assertTrue(result.isSuccess)
        val resolvedPlan = result.getOrThrow()
        assertEquals(1, resolvedPlan.ops.size)
        val op = resolvedPlan.ops[0]
        
        // Expansion adds T3 but skips T2 (open, not done)
        assertEquals(2, op.targetIds.size)
        assertTrue(op.targetIds.contains("t1"))
        assertTrue(op.targetIds.contains("t3"))
        assertFalse(op.targetIds.contains("t2"))
        
        assertEquals("Reopen 2 task(s)", op.summary)
    }
}
