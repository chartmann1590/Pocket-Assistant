package com.charles.pocketassistant.ai.local

import com.charles.pocketassistant.ai.parser.AiJsonParser
import com.charles.pocketassistant.ai.tasks.BulkTaskPlanParser
import com.charles.pocketassistant.ai.tasks.PlanResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Round 23: GPU -> CPU retry for bulk-plan generation.
 *
 * Device evidence (Sakura, Pixel 8 Pro, Dec 26 2026): the GPU backend
 * degenerated bulk-plan output into echoed fragments, while the CPU route
 * returned a clean JSON plan. The engine must now:
 *  - pin GPU for attempt 1,
 *  - return the plan as soon as it parses VALID — never retry. An honest
 *    zero-match plan (parsed JSON, empty ops = Invalid NO_OPS) also passes
 *    through un-retried; the ViewModel surfaces it exactly as today,
 *  - retry the SAME prompt exactly once on CPU when attempt 1 is INVALID
 *    with a garbling code (NO_JSON / BAD_JSON / INVALID_PLAN) or the parser
 *    threw,
 *  - fail honestly (nothing changed in the DB) when the CPU retry is also
 *    invalid or the bridge itself fails.
 *
 * The tests subclass [LocalLlmEngine] and override [generateOnBackend] (the
 * Round-23 test seam) to script fake generations, so no native LiteRT libs
 * and no model file are needed. [isAvailable] is overridden to true.
 */
class Round23BulkPlanRetryTest {

    /** A clean, valid plan: one complete op targeting T1. */
    private val cleanPlan = """
        {"reply":"Done","ops":[{"verb":"complete","targets":[{"indices":["T1"]}]}]}
    """.trimIndent()

    /** An honest zero-match plan: valid, empty ops + explanatory reply. */
    private val zeroMatchPlan = """
        {"reply":"Nothing matches that request.","ops":[]}
    """.trimIndent()

    /** Garbled output — the GPU-degeneration shape seen on the Pixel 8 Pro. */
    private val garbled = "你好！有什么我可以帮你的吗？ {\"reply\":\"\"} " +
        "Buy milk Buy milk Buy milk Buy milk Buy milk Buy milk Buy milk"

    private data class Call(val backend: String, val prompt: String)

    /**
     * Engine test double: scripted generations per backend, recorded call
     * order. A [null] scripted output means "the bridge itself failed".
     */
    private class TestEngine(
        private val gpuOutputs: List<String?>,
        private val cpuOutputs: List<String?>
    ) : LocalLlmEngine(
        // LocalModelManager and LiteRtLmBridge are never touched: isAvailable(),
        // generateOnBackend(), modelPathForBulkPlan(), and profileIdForBulkPlan()
        // are all overridden below.
        null,
        AiJsonParser(),
        null
    ) {
        val calls = mutableListOf<Call>()

        override fun isAvailable(): Boolean = true

        override fun modelPathForBulkPlan(): String = "/fake/model/path"

        override suspend fun profileIdForBulkPlan(): String? = null

        override suspend fun generateOnBackend(
            modelPath: String,
            prompt: String,
            profileId: String?,
            backendName: String
        ): String? {
            calls.add(Call(backendName, prompt))
            val script = when (backendName) {
                "GPU" -> gpuOutputs
                "CPU" -> cpuOutputs
                else -> emptyList()
            }
            val index = calls.count { it.backend == backendName } - 1
            return script.getOrNull(index)
        }
    }

    private fun engineFor(gpu: List<String?>, cpu: List<String?>): TestEngine =
        TestEngine(gpu, cpu)

    private val candidates = "T1 | Buy milk | due 2026-12-20 | open"

    /**
     * GPU garbled -> CPU clean: the CPU plan is returned and the prompt is
     * identical for both attempts.
     */
    @Test
    fun `gpu garbled then cpu clean returns the cpu plan`() = runBlocking {
        val e = engineFor(listOf(garbled), listOf(cleanPlan))
        val result = e.answerTaskPlan("complete the milk task", candidates, allowCreateHint = false)

        assertTrue("result must be success", result.isSuccess)
        val raw = result.getOrNull().orEmpty()
        assertTrue(
            "returned plan must parse valid",
            BulkTaskPlanParser.parse(raw) is PlanResult.Valid
        )
        assertEquals("exactly two generations", 2, e.calls.size)
        assertEquals("attempt 1 must pin GPU", "GPU", e.calls[0].backend)
        assertEquals("attempt 2 must pin CPU", "CPU", e.calls[1].backend)
        assertEquals("retry must use the SAME prompt", e.calls[0].prompt, e.calls[1].prompt)
    }

    /** GPU clean: the plan is returned and CPU is never called. */
    @Test
    fun `gpu clean is never retried on cpu`() = runBlocking {
        val e = engineFor(listOf(cleanPlan), listOf(cleanPlan))
        val result = e.answerTaskPlan("complete the milk task", candidates, allowCreateHint = false)

        assertTrue("result must be success", result.isSuccess)
        assertEquals("returned plan must be the GPU plan", cleanPlan, result.getOrNull())
        assertEquals("bridge called exactly once", 1, e.calls.size)
        assertEquals("GPU", e.calls[0].backend)
    }

    /**
     * Honest zero-match plan: the JSON parses fine but the model proposes no
     * operations (Invalid NO_OPS). That is the "if nothing matches, say so"
     * answer, not garbling — it must pass through un-retried so the ViewModel
     * surfaces it exactly as today (localized nothing-changed line).
     */
    @Test
    fun `honest zero-match plan is never retried`() = runBlocking {
        val e = engineFor(listOf(zeroMatchPlan), listOf(cleanPlan))
        val result = e.answerTaskPlan("delete everything", candidates, allowCreateHint = false)

        assertTrue("result must be success", result.isSuccess)
        assertEquals("zero-match text passed through untouched", zeroMatchPlan, result.getOrNull())
        assertEquals("bridge called exactly once", 1, e.calls.size)
        assertEquals("GPU", e.calls[0].backend)
    }

    /** Both attempts garbled: honest failure, and the message names the retry. */
    @Test
    fun `both garbled fails honestly with retry in the message`() = runBlocking {
        val e = engineFor(listOf(garbled), listOf(garbled))
        val result = e.answerTaskPlan("complete the milk task", candidates, allowCreateHint = false)

        assertTrue("result must be failure", result.isFailure)
        val message = result.exceptionOrNull()?.message.orEmpty()
        assertTrue(
            "message must mention the CPU retry: $message",
            message.contains("CPU retry", ignoreCase = true)
        )
        assertEquals("exactly two generations, never more", 2, e.calls.size)
        assertEquals("GPU", e.calls[0].backend)
        assertEquals("CPU", e.calls[1].backend)
    }

    /**
     * GPU garbled, CPU bridge itself fails (null): same honest failure as
     * today — no crash, no silent success, nothing changes.
     */
    @Test
    fun `gpu garbled then cpu bridge failure surfaces honest failure`() = runBlocking {
        val e = engineFor(listOf(garbled), listOf(null))
        val result = e.answerTaskPlan("complete the milk task", candidates, allowCreateHint = false)

        assertTrue("result must be failure", result.isFailure)
        val message = result.exceptionOrNull()?.message.orEmpty()
        assertTrue(
            "message must mention the CPU retry: $message",
            message.contains("CPU retry", ignoreCase = true)
        )
        assertEquals("GPU then CPU only", 2, e.calls.size)
        assertEquals("CPU", e.calls[1].backend)
    }

    /** GPU bridge itself fails before any output: honest failure, no retry. */
    @Test
    fun `gpu bridge failure surfaces honest failure without retry`() = runBlocking {
        val e = engineFor(listOf(null), emptyList())
        val result = e.answerTaskPlan("complete the milk task", candidates, allowCreateHint = false)

        assertTrue("result must be failure", result.isFailure)
        assertEquals(
            "The local model failed to run on this device.",
            result.exceptionOrNull()?.message
        )
        assertEquals("no retry when GPU produced no output at all", 1, e.calls.size)
        assertEquals("GPU", e.calls[0].backend)
    }

    /**
     * GPU returns blank cleaned output: honest failure as today, no retry
     * (the model produced no response at all, not a garbled plan).
     */
    @Test
    fun `gpu blank output fails honestly without retry`() = runBlocking {
        val e = engineFor(listOf("   "), emptyList())
        val result = e.answerTaskPlan("complete the milk task", candidates, allowCreateHint = false)

        assertTrue("result must be failure", result.isFailure)
        assertEquals(
            "The local model did not return a response.",
            result.exceptionOrNull()?.message
        )
        assertEquals(1, e.calls.size)
    }

    /**
     * GPU plan parses but CPU retry would produce a DIFFERENT valid plan:
     * the GPU plan is returned untouched — the retry only happens on invalid
     * GPU output.
     */
    @Test
    fun `gpu valid plan returned before cpu is even consulted`() = runBlocking {
        val e = engineFor(listOf(cleanPlan), listOf(garbled))
        val result = e.answerTaskPlan("complete the milk task", candidates, allowCreateHint = false)

        assertTrue("result must be success", result.isSuccess)
        assertEquals("GPU plan returned untouched", cleanPlan, result.getOrNull())
        assertEquals(1, e.calls.size)
    }

    /**
     * GPU garbled, CPU answers with an honest zero-match: the CPU text is
     * passed through (success) — the ViewModel then posts the localized
     * nothing-changed line, exactly as it would for a plain zero-match.
     */
    @Test
    fun `gpu garbled then cpu honest zero-match passes through`() = runBlocking {
        val e = engineFor(listOf(garbled), listOf(zeroMatchPlan))
        val result = e.answerTaskPlan("delete everything", candidates, allowCreateHint = false)

        assertTrue("result must be success", result.isSuccess)
        assertEquals("CPU zero-match text passed through", zeroMatchPlan, result.getOrNull())
        assertEquals("GPU then CPU only", 2, e.calls.size)
        assertEquals("GPU", e.calls[0].backend)
        assertEquals("CPU", e.calls[1].backend)
    }
}