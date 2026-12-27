package com.charles.pocketassistant.ai.tasks

import com.charles.pocketassistant.data.db.entity.TaskEntity
import org.junit.Assert.*
import org.junit.Test

/**
 * Round 4r: executor-side quantifier awareness tests.
 *
 * Round-22 update: a bare plural text selector that matches MULTIPLE open tasks
 * now expands to ALL of them (the user named a class). SINGULAR ("first"/"one"/
 * "the X") still resolves to the first match only; ALL keeps full expansion.
 *
 * Test cases:
 *  1. all=3: "mark all R4Zebra tasks done" resolves 3 (4q safeguard, regression)
 *  2. first=1: "mark the first R4Zebra task done" resolves 1 (first candidate T1)
 *  3. reopen singular=1: "reopen the first R4Zebra task" resolves 1
 *  4. ambiguous plural=3: "mark R4Zebra tasks done" expands to ALL 3 (Round-22)
 *  5. no expansion for singular: SINGULAR quantifier never triggers expandAllCoverage
 *  6. indices respected with singular quantifier: T2 stays T2
 *  7. spanish all=3: "marca todas las tareas R4Zebra" resolves 3 (bilingual gate)
 *  8. english every=3: "mark every R4Zebra task done" resolves 3
 *  9. spanish first=1: "marca la primera tarea R4Zebra" resolves 1
 */
class Round4rQuantifierTest {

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
    fun `all instruction resolves all 3 Zebras (4q safeguard regression)`() {
        val candidates = listOf(
            task("t1", "R4Zebra alpha", isDone = false),
            task("t2", "R4Zebra beta", isDone = false),
            task("t3", "R4Zebra gamma", isDone = false)
        )
        val allTasks = candidates

        // Model output: single text target (app will expand)
        val plan = BulkTaskPlan(
            reply = "Marking 3 R4Zebra tasks done.",
            ops = listOf(
                BulkOp(
                    verb = "complete",
                    targets = listOf(
                        Selector(text = "R4Zebra")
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
        
        // 4q safeguard should have expanded to all 3 Zebras
        assertEquals(3, op.targetIds.size)
        assertTrue(op.targetIds.contains("t1"))
        assertTrue(op.targetIds.contains("t2"))
        assertTrue(op.targetIds.contains("t3"))
        
        assertEquals("Complete 3 task(s)", op.summary)
    }

    @Test
    fun `first instruction resolves only 1 Zebra (T1)`() {
        val candidates = listOf(
            task("t1", "R4Zebra alpha", isDone = false),
            task("t2", "R4Zebra beta", isDone = false),
            task("t3", "R4Zebra gamma", isDone = false)
        )
        val allTasks = candidates

        // Model output: bare text target (executor should resolve to first match only)
        val plan = BulkTaskPlan(
            reply = "Marking 1 task done.",
            ops = listOf(
                BulkOp(
                    verb = "complete",
                    targets = listOf(
                        Selector(text = "R4Zebra")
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
            userInstruction = "mark the first R4Zebra task done"
        )

        assertTrue(result.isSuccess)
        val resolvedPlan = result.getOrThrow()
        assertEquals(1, resolvedPlan.ops.size)
        val op = resolvedPlan.ops[0]
        
        // Singular quantifier: resolve to first candidate only (T1)
        assertEquals(1, op.targetIds.size)
        assertEquals("t1", op.targetIds[0])
        
        assertEquals("Complete 1 task(s)", op.summary)
    }

    @Test
    fun `reopen first instruction resolves only 1 task`() {
        val candidates = listOf(
            task("t1", "R4Zebra alpha", isDone = true),
            task("t2", "R4Zebra beta", isDone = false),
            task("t3", "R4Zebra gamma", isDone = true)
        )
        val allTasks = candidates

        // Model output: bare text target with done selector
        val plan = BulkTaskPlan(
            reply = "Reopening 1 task.",
            ops = listOf(
                BulkOp(
                    verb = "reopen",
                    targets = listOf(
                        Selector(selector = "done", text = "R4Zebra")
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
            userInstruction = "reopen the first R4Zebra task"
        )

        assertTrue(result.isSuccess)
        val resolvedPlan = result.getOrThrow()
        assertEquals(1, resolvedPlan.ops.size)
        val op = resolvedPlan.ops[0]
        
        // Singular quantifier: resolve to first match only
        // T1 is done and matches "R4Zebra", so it should be the first match
        assertEquals(1, op.targetIds.size)
        assertEquals("t1", op.targetIds[0])
        
        assertEquals("Reopen 1 task(s)", op.summary)
    }

    @Test
    fun `ambiguous bare plural instruction expands to all matching tasks (Round-22)`() {
        val candidates = listOf(
            task("t1", "R4Zebra alpha", isDone = false),
            task("t2", "R4Zebra beta", isDone = false),
            task("t3", "R4Zebra gamma", isDone = false)
        )
        val allTasks = candidates

        // Model output: bare text target (no quantifier in instruction)
        val plan = BulkTaskPlan(
            reply = "Marking tasks done.",
            ops = listOf(
                BulkOp(
                    verb = "complete",
                    targets = listOf(
                        Selector(text = "R4Zebra")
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
            userInstruction = "mark R4Zebra tasks done" // no "all", no "first"
        )

        assertTrue(result.isSuccess)
        val resolvedPlan = result.getOrThrow()
        assertEquals(1, resolvedPlan.ops.size)
        val op = resolvedPlan.ops[0]

        // Round-22: bare plural text selector matching multiple open tasks
        // expands to ALL matches — the user named a class, not one member.
        assertEquals(3, op.targetIds.size)
        assertTrue(op.targetIds.contains("t1"))
        assertTrue(op.targetIds.contains("t2"))
        assertTrue(op.targetIds.contains("t3"))

        assertEquals("Complete 3 task(s)", op.summary)
    }

    @Test
    fun `singular quantifier never triggers expandAllCoverage`() {
        val candidates = listOf(
            task("t1", "R4Zebra alpha", isDone = false),
            task("t2", "R4Zebra beta", isDone = false)
        )
        val allTasks = candidates

        // Model output: bare text target
        val plan = BulkTaskPlan(
            reply = "Marking 1 task done.",
            ops = listOf(
                BulkOp(
                    verb = "complete",
                    targets = listOf(
                        Selector(text = "R4Zebra")
                    )
                )
            )
        )

        // Test with SINGULAR quantifier
        val quantifier = BulkTaskExecutor.extractQuantifier("mark the first R4Zebra task done")
        assertEquals(BulkTaskExecutor.QuantifierType.SINGULAR, quantifier)

        // Test with AMBIGUOUS quantifier
        val quantifier2 = BulkTaskExecutor.extractQuantifier("mark R4Zebra tasks done")
        assertEquals(BulkTaskExecutor.QuantifierType.AMBIGUOUS, quantifier2)

        // Test with ALL quantifier
        val quantifier3 = BulkTaskExecutor.extractQuantifier("mark all R4Zebra tasks done")
        assertEquals(BulkTaskExecutor.QuantifierType.ALL, quantifier3)

        // Verify that SINGULAR/AMBIGUOUS don't expand
        val result = BulkTaskExecutor.preview(
            plan = plan,
            allTasks = allTasks,
            candidates = candidates,
            nowMillis = now,
            defaultZone = "UTC",
            userInstruction = "mark the first R4Zebra task done"
        )

        assertTrue(result.isSuccess)
        val resolvedPlan = result.getOrThrow()
        val op = resolvedPlan.ops[0]
        
        // Should resolve to exactly 1, not expand to 2
        assertEquals(1, op.targetIds.size)
    }

    @Test
    fun `indices are respected even with singular quantifier`() {
        val candidates = listOf(
            task("t1", "R4Zebra alpha", isDone = false),
            task("t2", "R4Zebra beta", isDone = false),
            task("t3", "R4Zebra gamma", isDone = false)
        )
        val allTasks = candidates

        // Model output: specific index T2 (not T1)
        val plan = BulkTaskPlan(
            reply = "Marking 1 task done.",
            ops = listOf(
                BulkOp(
                    verb = "complete",
                    targets = listOf(
                        Selector(indices = listOf("T2"))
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
            userInstruction = "mark the first R4Zebra task done"
        )

        assertTrue(result.isSuccess)
        val resolvedPlan = result.getOrThrow()
        val op = resolvedPlan.ops[0]
        
        // When indices are used, respect what the model addressed (T2, not T1)
        assertEquals(1, op.targetIds.size)
        assertEquals("t2", op.targetIds[0])
    }

    @Test
    fun `spanish all instruction resolves all 3 Zebras`() {
        val candidates = listOf(
            task("t1", "R4Zebra alpha", isDone = false),
            task("t2", "R4Zebra beta", isDone = false),
            task("t3", "R4Zebra gamma", isDone = false)
        )
        val allTasks = candidates

        // Model output: single text target; Spanish "todas" must classify as ALL
        val plan = BulkTaskPlan(
            reply = "Marcando las 3 tareas R4Zebra.",
            ops = listOf(
                BulkOp(
                    verb = "complete",
                    targets = listOf(
                        Selector(text = "R4Zebra")
                    )
                )
            )
        )

        assertEquals(
            BulkTaskExecutor.QuantifierType.ALL,
            BulkTaskExecutor.extractQuantifier("marca todas las tareas R4Zebra como hechas")
        )

        val result = BulkTaskExecutor.preview(
            plan = plan,
            allTasks = allTasks,
            candidates = candidates,
            nowMillis = now,
            defaultZone = "UTC",
            userInstruction = "marca todas las tareas R4Zebra como hechas"
        )

        assertTrue(result.isSuccess)
        val op = result.getOrThrow().ops[0]
        // Spanish "todas" = all: no trim, text target keeps all 3 matches
        assertEquals(3, op.targetIds.size)
        assertEquals("Complete 3 task(s)", op.summary)
    }

    @Test
    fun `english every instruction resolves all 3 Zebras`() {
        val candidates = listOf(
            task("t1", "R4Zebra alpha", isDone = false),
            task("t2", "R4Zebra beta", isDone = false),
            task("t3", "R4Zebra gamma", isDone = false)
        )
        val allTasks = candidates

        val plan = BulkTaskPlan(
            reply = "Marking 3 R4Zebra tasks done.",
            ops = listOf(
                BulkOp(
                    verb = "complete",
                    targets = listOf(
                        Selector(text = "R4Zebra")
                    )
                )
            )
        )

        assertEquals(
            BulkTaskExecutor.QuantifierType.ALL,
            BulkTaskExecutor.extractQuantifier("mark every R4Zebra task done")
        )

        val result = BulkTaskExecutor.preview(
            plan = plan,
            allTasks = allTasks,
            candidates = candidates,
            nowMillis = now,
            defaultZone = "UTC",
            userInstruction = "mark every R4Zebra task done"
        )

        assertTrue(result.isSuccess)
        val op = result.getOrThrow().ops[0]
        assertEquals(3, op.targetIds.size)
        assertEquals("Complete 3 task(s)", op.summary)
    }

    @Test
    fun `spanish first instruction resolves only 1 Zebra`() {
        val candidates = listOf(
            task("t1", "R4Zebra alpha", isDone = false),
            task("t2", "R4Zebra beta", isDone = false),
            task("t3", "R4Zebra gamma", isDone = false)
        )
        val allTasks = candidates

        val plan = BulkTaskPlan(
            reply = "Marcando la primera tarea.",
            ops = listOf(
                BulkOp(
                    verb = "complete",
                    targets = listOf(
                        Selector(text = "R4Zebra")
                    )
                )
            )
        )

        assertEquals(
            BulkTaskExecutor.QuantifierType.SINGULAR,
            BulkTaskExecutor.extractQuantifier("marca la primera tarea R4Zebra como hecha")
        )

        val result = BulkTaskExecutor.preview(
            plan = plan,
            allTasks = allTasks,
            candidates = candidates,
            nowMillis = now,
            defaultZone = "UTC",
            userInstruction = "marca la primera tarea R4Zebra como hecha"
        )

        assertTrue(result.isSuccess)
        val op = result.getOrThrow().ops[0]
        // Spanish "la primera" = the first: resolve to first candidate only
        assertEquals(1, op.targetIds.size)
        assertEquals("t1", op.targetIds[0])
        assertEquals("Complete 1 task(s)", op.summary)
    }

    // ---- Round 5: Spanish bulk commands (brief checklist D item 3) ----

    @Test
    fun `spanish singular shape marca la primera como completada resolves 1 task`() {
        val candidates = listOf(
            task("t1", "R4Zebra alpha", isDone = false),
            task("t2", "R4Zebra beta", isDone = false),
            task("t3", "R4Zebra gamma", isDone = false)
        )

        assertEquals(
            BulkTaskExecutor.QuantifierType.SINGULAR,
            BulkTaskExecutor.extractQuantifier("marca la primera tarea R4Zebra como completada")
        )

        val plan = BulkTaskPlan(
            reply = "Marcando 1 tarea.",
            ops = listOf(
                BulkOp(
                    verb = "complete",
                    targets = listOf(
                        Selector(text = "R4Zebra")
                    )
                )
            )
        )

        val result = BulkTaskExecutor.preview(
            plan = plan,
            allTasks = candidates,
            candidates = candidates,
            nowMillis = now,
            defaultZone = "UTC",
            userInstruction = "marca la primera tarea R4Zebra como completada"
        )

        assertTrue(result.isSuccess)
        val op = result.getOrThrow().ops[0]
        assertEquals(1, op.targetIds.size)
        assertEquals("t1", op.targetIds[0])
    }

    @Test
    fun `spanish all shape marca todas las tareas como completadas resolves 3 tasks`() {
        val candidates = listOf(
            task("t1", "R4Zebra alpha", isDone = false),
            task("t2", "R4Zebra beta", isDone = false),
            task("t3", "R4Zebra gamma", isDone = false)
        )

        assertEquals(
            BulkTaskExecutor.QuantifierType.ALL,
            BulkTaskExecutor.extractQuantifier("marca todas las tareas R4Zebra como completadas")
        )

        val plan = BulkTaskPlan(
            reply = "Marcando 3 tareas.",
            ops = listOf(
                BulkOp(
                    verb = "complete",
                    targets = listOf(
                        Selector(text = "R4Zebra")
                    )
                )
            )
        )

        val result = BulkTaskExecutor.preview(
            plan = plan,
            allTasks = candidates,
            candidates = candidates,
            nowMillis = now,
            defaultZone = "UTC",
            userInstruction = "marca todas las tareas R4Zebra como completadas"
        )

        assertTrue(result.isSuccess)
        val op = result.getOrThrow().ops[0]
        assertEquals(3, op.targetIds.size)
        assertTrue(op.targetIds.contains("t1"))
        assertTrue(op.targetIds.contains("t2"))
        assertTrue(op.targetIds.contains("t3"))
    }

    // ---- Round 22: multi-match expansion ----

    @Test
    fun `the three R4Zebra tasks expands to all 3 (Round-22 bug fix)`() {
        val candidates = listOf(
            task("t1", "R4Zebra alpha", isDone = false),
            task("t2", "R4Zebra beta", isDone = false),
            task("t3", "R4Zebra gamma", isDone = false)
        )

        // "the three" is plural-quantity wording, NOT singular.
        assertEquals(
            BulkTaskExecutor.QuantifierType.AMBIGUOUS,
            BulkTaskExecutor.extractQuantifier("mark the three R4Zebra tasks as done")
        )

        val plan = BulkTaskPlan(
            reply = "Marking 3 R4Zebra tasks done.",
            ops = listOf(
                BulkOp(
                    verb = "complete",
                    targets = listOf(
                        Selector(text = "R4Zebra")
                    )
                )
            )
        )

        val result = BulkTaskExecutor.preview(
            plan = plan,
            allTasks = candidates,
            candidates = candidates,
            nowMillis = now,
            defaultZone = "UTC",
            userInstruction = "mark the three R4Zebra tasks as done"
        )

        assertTrue(result.isSuccess)
        val op = result.getOrThrow().ops[0]
        // Round-22: plural-quantity wording + multi-match text selector = ALL matches.
        assertEquals(3, op.targetIds.size)
        assertTrue(op.targetIds.contains("t1"))
        assertTrue(op.targetIds.contains("t2"))
        assertTrue(op.targetIds.contains("t3"))
        assertEquals("Complete 3 task(s)", op.summary)
    }

    @Test
    fun `single-match text selector still resolves exactly 1 task (Round-22)`() {
        val candidates = listOf(
            task("t1", "R4Zebra alpha", isDone = false),
            task("t2", "Shopping list", isDone = false),
            task("t3", "Groceries", isDone = false)
        )

        // Only one task matches "Shopping" — expansion must NOT inflate it.
        val plan = BulkTaskPlan(
            reply = "Marking 1 task done.",
            ops = listOf(
                BulkOp(
                    verb = "complete",
                    targets = listOf(
                        Selector(text = "Shopping")
                    )
                )
            )
        )

        val result = BulkTaskExecutor.preview(
            plan = plan,
            allTasks = candidates,
            candidates = candidates,
            nowMillis = now,
            defaultZone = "UTC",
            userInstruction = "mark the shopping task done"
        )

        assertTrue(result.isSuccess)
        val op = result.getOrThrow().ops[0]
        assertEquals(1, op.targetIds.size)
        assertEquals("t2", op.targetIds[0])
    }

    @Test
    fun `zero-match text selector fails honestly (Round-22)`() {
        val candidates = listOf(
            task("t1", "R4Zebra alpha", isDone = false),
            task("t2", "Shopping list", isDone = false)
        )

        val plan = BulkTaskPlan(
            reply = "",
            ops = listOf(
                BulkOp(
                    verb = "complete",
                    targets = listOf(
                        Selector(text = "Nonexistent")
                    )
                )
            )
        )

        val result = BulkTaskExecutor.preview(
            plan = plan,
            allTasks = candidates,
            candidates = candidates,
            nowMillis = now,
            defaultZone = "UTC",
            userInstruction = "mark the nonexistent task done"
        )

        // Zero matches must fail, not silently succeed with 0 targets.
        assertTrue(result.isFailure)
    }

    @Test
    fun `the two X tasks is not classified singular (Round-22)`() {
        assertEquals(
            BulkTaskExecutor.QuantifierType.AMBIGUOUS,
            BulkTaskExecutor.extractQuantifier("mark the two overdue tasks done")
        )
        // But "the first" still is singular.
        assertEquals(
            BulkTaskExecutor.QuantifierType.SINGULAR,
            BulkTaskExecutor.extractQuantifier("mark the first task done")
        )
        // And "the task" (non-numeric) is still singular-shaped.
        assertEquals(
            BulkTaskExecutor.QuantifierType.SINGULAR,
            BulkTaskExecutor.extractQuantifier("mark the task done")
        )
    }
}