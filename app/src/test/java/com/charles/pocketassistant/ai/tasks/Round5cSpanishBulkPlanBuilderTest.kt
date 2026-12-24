package com.charles.pocketassistant.ai.tasks

import com.charles.pocketassistant.data.db.entity.TaskEntity
import org.junit.Assert.*
import org.junit.Test

/**
 * Round 5c defect 1: deterministic Spanish bulk plans.
 *
 * The on-device model mangles known Spanish bulk shapes under the es prompt
 * (device test: "marca todas las tareas R4Zebra como completadas" over a
 * 3-candidate seed came back as the garbled reply
 * "Marcando las R4ZebrabrasasR4tascomohechasla" with zero ops). These tests pin
 * the deterministic builder: the exact device instruction must produce a
 * complete plan resolving exactly the 3 seeded candidates WITHOUT any model
 * output, the singular shape must resolve the first candidate only, an
 * unmatched fragment must fail honestly, and done-state rules must hold.
 */
class Round5cSpanishBulkPlanBuilderTest {

    private val now = 1703328000000L // fixed clock, same convention as round 4q

    private fun task(id: String, title: String, isDone: Boolean = false): TaskEntity {
        return TaskEntity(
            id = id,
            itemId = null,
            title = title,
            details = null,
            dueAt = null,
            isDone = isDone,
            createdAt = now,
            dueAtLocal = null,
        )
    }

    private fun seed(): List<TaskEntity> = listOf(
        task("t1", "R4Zebra alpha", isDone = false),
        task("t2", "R4Zebra beta", isDone = false),
        task("t3", "R4Zebra gamma", isDone = false),
    )

    private fun resolveViaExecutor(
        plan: BulkTaskPlan,
        instruction: String,
        allTasks: List<TaskEntity>,
    ): BulkTaskExecutor.ResolvedPlan {
        val keyword = instruction.lowercase()
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length > 2 }
            .joinToString(" ")
        val candidates = TaskSelectorEvaluator.prefilter(allTasks, keyword, 60)
        val result = BulkTaskExecutor.preview(
            plan = plan,
            allTasks = allTasks,
            candidates = candidates,
            nowMillis = now,
            defaultZone = "UTC",
            userInstruction = instruction,
        )
        assertTrue("preview must succeed: ${result.exceptionOrNull()?.message}", result.isSuccess)
        return result.getOrThrow()
    }

    @Test
    fun `debug fragment extraction`() {
        val cases = listOf(
            "marca todas las tareas R4Zebra como completadas",
            "marca la primera tarea R4Zebra como completada",
            "borra todas las tareas R4Zebra",
            "reabre todas las tareas R4Zebra",
        )
        for (c in cases) {
            val f = BulkTaskExecutor.extractAllFragment(c)
            val q = BulkTaskExecutor.extractQuantifier(c)
            println("[$c] -> fragment=$f quantifier=$q")
        }
    }

    @Test
    fun `exact device instruction resolves all 3 Zebras without model output`() {
        val instruction = "marca todas las tareas R4Zebra como completadas"
        val allTasks = seed()

        val plan = SpanishBulkPlanBuilder.buildOrNull(instruction)
        assertNotNull("builder must own the device instruction shape", plan)
        assertEquals(1, plan!!.ops.size)
        assertEquals("complete", plan.ops[0].verb)

        // Validate through the real parser, then resolve through the real executor.
        val parsed = BulkTaskPlanParser.validate(plan)
        assertTrue(parsed is PlanResult.Valid)
        val resolved = resolveViaExecutor(
            plan = (parsed as PlanResult.Valid).plan,
            instruction = instruction,
            allTasks = allTasks,
        )

        val op = resolved.ops[0]
        assertEquals(3, op.targetIds.size)
        assertTrue(op.targetIds.containsAll(listOf("t1", "t2", "t3")))
        assertEquals("Complete 3 task(s)", op.summary)
    }

    @Test
    fun `singular instruction resolves exactly the first candidate`() {
        val instruction = "marca la primera tarea R4Zebra como completada"
        val allTasks = seed()

        val plan = SpanishBulkPlanBuilder.buildOrNull(instruction)
        assertNotNull(plan)
        val parsed = BulkTaskPlanParser.validate(plan!!)
        assertTrue(parsed is PlanResult.Valid)
        val resolved = resolveViaExecutor(
            plan = (parsed as PlanResult.Valid).plan,
            instruction = instruction,
            allTasks = allTasks,
        )

        val op = resolved.ops[0]
        assertEquals(1, op.targetIds.size)
        assertEquals("t1", op.targetIds[0]) // first candidate by id
        assertEquals("Complete 1 task(s)", op.summary)
    }

    @Test
    fun `unmatched fragment fails honestly with zero mutations`() {
        val instruction = "marca todas las tareas R4Zebra-NOPE como completadas"
        val allTasks = seed()

        val plan = SpanishBulkPlanBuilder.buildOrNull(instruction)
        assertNotNull(plan)
        val parsed = BulkTaskPlanParser.validate(plan!!)
        assertTrue(parsed is PlanResult.Valid)
        val result = BulkTaskExecutor.preview(
            plan = (parsed as PlanResult.Valid).plan,
            allTasks = allTasks,
            candidates = emptyList(), // no candidates match the fragment
            nowMillis = now,
            defaultZone = "UTC",
            userInstruction = instruction,
        )
        assertTrue(result.isFailure)
        val message = result.exceptionOrNull()?.message ?: ""
        assertTrue(
            "honest zero-match failure, got: $message",
            message.contains("matched no tasks")
        )
    }

    @Test
    fun `complete skips already-done tasks`() {
        val allTasks = listOf(
            task("t1", "R4Zebra alpha", isDone = false),
            task("t2", "R4Zebra beta", isDone = true), // already done
            task("t3", "R4Zebra gamma", isDone = false),
        )
        val instruction = "marca todas las tareas R4Zebra como completadas"

        val plan = SpanishBulkPlanBuilder.buildOrNull(instruction)!!
        val resolved = resolveViaExecutor(plan, instruction, allTasks)

        val op = resolved.ops[0]
        assertEquals(2, op.targetIds.size)
        assertTrue(op.targetIds.containsAll(listOf("t1", "t3")))
        assertFalse(op.targetIds.contains("t2"))
    }

    @Test
    fun `reopen targets only done tasks`() {
        val allTasks = listOf(
            task("t1", "R4Zebra alpha", isDone = true),
            task("t2", "R4Zebra beta", isDone = false), // open, never reopened
            task("t3", "R4Zebra gamma", isDone = true),
        )
        val instruction = "reabre todas las tareas R4Zebra"

        val plan = SpanishBulkPlanBuilder.buildOrNull(instruction)
        assertNotNull(plan)
        assertEquals("reopen", plan!!.ops[0].verb)
        val resolved = resolveViaExecutor(plan, instruction, allTasks)

        val op = resolved.ops[0]
        assertEquals(2, op.targetIds.size)
        assertTrue(op.targetIds.containsAll(listOf("t1", "t3")))
        assertFalse(op.targetIds.contains("t2"))
        assertEquals("Reopen 2 task(s)", op.summary)
    }

    @Test
    fun `delete instruction builds a delete op over real candidates`() {
        val allTasks = seed()
        val instruction = "borra todas las tareas R4Zebra"

        val plan = SpanishBulkPlanBuilder.buildOrNull(instruction)
        assertNotNull(plan)
        assertEquals("delete", plan!!.ops[0].verb)
        val resolved = resolveViaExecutor(plan, instruction, allTasks)
        assertEquals(3, resolved.ops[0].targetIds.size)
    }

    @Test
    fun `unknown shape returns null so the model path stays untouched`() {
        // Not a bulk shape at all.
        assertNull(SpanishBulkPlanBuilder.buildOrNull("what is the weather?"))
        // English bulk shapes belong to the model path (the builder is ES-only).
        assertNull(SpanishBulkPlanBuilder.buildOrNull("mark all R4Zebra tasks done"))
        // Spanish shape with no scope signal (no fragment, no quantifier).
        assertNull(SpanishBulkPlanBuilder.buildOrNull("marca tareas completadas"))
    }
}