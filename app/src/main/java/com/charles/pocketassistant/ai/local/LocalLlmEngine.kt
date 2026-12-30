package com.charles.pocketassistant.ai.local

import android.util.Log
import com.charles.pocketassistant.ai.parser.AiJsonParser
import com.charles.pocketassistant.ai.prompt.PromptFactory
import com.charles.pocketassistant.domain.model.AssistantChatResult
import com.charles.pocketassistant.domain.model.AiExtractionResult
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first

@Singleton
open class LocalLlmEngine @Inject constructor(
    private val localModelManager: LocalModelManager?,
    private val parser: AiJsonParser,
    private val liteRtLmBridge: LiteRtLmBridge?
) {
    companion object {
        private const val TAG = "LocalLlmEngine"

        /**
         * Sanity checkers for the self-test diagnostic. @JvmStatic so the plain-JVM
         * unit test (SelfTestSanityTest) can call them without an engine instance.
         *
         * The critical contract: the 4b device returned the canned greeting
         * "你好！有什么我可以帮你的吗？" for EVERY prompt. Any checker that passes
         * that string is useless, so all three explicitly reject it.
         */
        @JvmStatic
        fun sanityCheckReady(raw: String?): Boolean {
            if (raw.isNullOrBlank()) return false
            val trimmed = raw.trim()
            // Reject the canned greeting shapes explicitly.
            if (trimmed.contains("你好") || trimmed.contains("有什么我可以帮你的吗")) return false
            return Regex("(?i)^READY\\b").containsMatchIn(trimmed)
        }

        @JvmStatic
        fun sanityCheckNumber(raw: String?): Boolean {
            if (raw.isNullOrBlank()) return false
            val trimmed = raw.trim()
            if (trimmed.contains("你好") || trimmed.contains("有什么我可以帮你的吗")) return false
            // Accept "4", "4.", "The answer is 4" — any standalone 4.
            return Regex("(?<![0-9])4(?![0-9])").containsMatchIn(trimmed)
        }

        @JvmStatic
        fun sanityCheckJson(raw: String?): Boolean {
            if (raw.isNullOrBlank()) return false
            val trimmed = raw.trim()
            if (trimmed.contains("你好") || trimmed.contains("有什么我可以帮你的吗")) return false
            // Must start with { and end with } — a JSON object, not [1,2,3] or text.
            return trimmed.startsWith("{") && trimmed.endsWith("}")
        }

        /**
         * Round-18: bulk-plan self-check. The bulk selector is the most fragile
         * output path (schema echo, thinking-channel leaks, empty ops arrays),
         * so Settings' self-test now exercises it with three synthetic candidates.
         *
         * The probe prompt asks the model to complete T2. A pass means:
         *  - the reply parses as a BulkTaskPlan (JSON block present, decodable),
         *  - it contains at least one op,
         *  - no op uses an index outside T1..T3 (the probe's candidate range).
         *
         * The probe deliberately does NOT assert the verb: a model that answers
         * "complete" with a create/edit op is still a working selector; what
         * matters is that it produces a VALID, in-range plan at all.
         */
        @JvmStatic
        fun sanityCheckBulkPlan(raw: String?): Boolean {
            if (raw.isNullOrBlank()) return false
            val trimmed = raw.trim()
            if (trimmed.contains("你好") || trimmed.contains("有什么我可以帮你的吗")) return false
            val result = runCatching {
                com.charles.pocketassistant.ai.tasks.BulkTaskPlanParser.parse(trimmed)
            }.getOrNull() ?: return false
            return when (result) {
                is com.charles.pocketassistant.ai.tasks.PlanResult.Valid -> {
                    val plan = result.plan
                    plan.ops.isNotEmpty() && plan.ops.all { op ->
                        op.targets.all { target ->
                            target.indices.all { idx ->
                                val n = idx.removePrefix("T").toIntOrNull()
                                n != null && n in 1..3
                            }
                        }
                    }
                }
                is com.charles.pocketassistant.ai.tasks.PlanResult.Invalid -> false
            }
        }

        /**
         * The synthetic candidate list for [sanityCheckBulkPlan]. Kept next to
         * the checker so the probe prompt and the checker stay in sync; the
         * unit test pins the same three indices.
         */
        @JvmField
        val BULK_SELFTEST_CANDIDATES: String =
            "T1 | Buy milk | due 2026-12-20 | open\n" +
                "T2 | Pay rent | due 2026-12-31 | open\n" +
                "T3 | Send report | due 2027-01-05 | done\n"
    }

    // Open so unit tests can script availability without a real model file.
    open fun isAvailable(): Boolean = localModelManager!!.isModelInstalled()

    suspend fun summarizeAndExtract(text: String): AiExtractionResult {
        if (!isAvailable()) {
            return AiExtractionResult(summary = "Local model is not installed.", classification = "unknown")
        }
        val modelPath = localModelManager!!.modelFile().absolutePath

        // First attempt with local-optimized prompt
        val prompt = PromptFactory.generalLocal(text)
        Log.d(TAG, "Extraction prompt length=${prompt.length}, input preview: ${text.take(120)}")
        val output = runPrompt(modelPath, prompt).getOrElse { error ->
            Log.e(TAG, "Local extraction failed", error)
            return AiExtractionResult(summary = readableFailure(error), classification = "unknown")
        }
        val cleanedOutput = cleanModelOutput(output)
        Log.d(TAG, "Raw model output (${output.length} chars): ${output.take(300)}")

        if (cleanedOutput.isNotBlank()) {
            val result = parser.parseOrFallback(cleanedOutput)
            // If result is good enough, return it
            if (!isLowQualityExtraction(result, text)) {
                return result
            }
            // Retry with a more directive prompt
            Log.d(TAG, "Low quality extraction (class=${result.classification}, summary=${result.summary.take(60)}), retrying...")
            val retryPrompt = PromptFactory.generalLocalRetry(text, result.classification.takeIf { it != "unknown" })
            val retryOutput = runPrompt(modelPath, retryPrompt).getOrNull()
            if (retryOutput != null) {
                val retryClean = cleanModelOutput(retryOutput)
                Log.d(TAG, "Retry output (${retryOutput.length} chars): ${retryOutput.take(300)}")
                if (retryClean.isNotBlank()) {
                    val retryResult = parser.parseOrFallback(retryClean)
                    if (!isLowQualityExtraction(retryResult, text)) {
                        return retryResult
                    }
                    // Return whichever result is better
                    return if (retryResult.summary.length > result.summary.length) retryResult else result
                }
            }
            return result
        }
        return AiExtractionResult(
            summary = "Local model did not return a response.",
            classification = "unknown"
        )
    }

    suspend fun answerQuestion(question: String, context: String): String {
        return answerQuestionStructured(question, context, allowActions = false).reply.ifBlank {
            "The local model did not return a response."
        }
    }

    suspend fun answerQuestionStructured(question: String, context: String, allowActions: Boolean): AssistantChatResult {
        if (!isAvailable()) {
            return AssistantChatResult(
                reply = "Local model is not installed. I can only answer from stored context after local AI is set up."
            )
        }
        val modelPath = localModelManager!!.modelFile().absolutePath

        // Use local-optimized prompt
        val prompt = PromptFactory.assistantChatLocal(question, context, allowActions)
        val output = runPrompt(modelPath, prompt).getOrElse { error ->
            Log.e(TAG, "Local assistant response failed", error)
            return AssistantChatResult(reply = readableFailure(error))
        }
        val cleanedOutput = cleanModelOutput(output)
        if (cleanedOutput.isBlank()) {
            return AssistantChatResult(reply = "The local model did not return a response.")
        }
        val result = parser.parseAssistantChatOrFallback(cleanedOutput)
        // If the reply is usable, return it
        if (result.reply.length >= 10 && !result.reply.startsWith("{")) {
            return result
        }
        // Retry with the simpler retry prompt
        Log.d(TAG, "Low quality assistant reply (${result.reply.length} chars), retrying with simpler prompt...")
        val retryPrompt = PromptFactory.assistantChatLocalRetry(question, context, allowActions)
        val retryOutput = runPrompt(modelPath, retryPrompt).getOrElse { error ->
            Log.e(TAG, "Local assistant retry failed", error)
            return result // Return whatever we got the first time
        }
        val retryClean = cleanModelOutput(retryOutput)
        if (retryClean.isBlank()) return result
        val retryResult = parser.parseAssistantChatOrFallback(retryClean)
        return if (retryResult.reply.length > result.reply.length) retryResult else result
    }

    /**
     * Round-4 Part 2: bulk task-op plan request.
     *
     * Returns the RAW cleaned model output for [com.charles.pocketassistant.ai.tasks.BulkTaskPlanParser]
     * to parse — the engine does NOT validate semantics here (the parser is the single
     * validation point). Failures are honest: caller gets a Result.failure and changes
     * nothing.
     *
     * Round-4k: prompt-budget enforcement. The candidate list is only included when
     * it fits the model's context window (4096 for qwen25_1_5b_instruct minus 512
     * output reserve minus 10% safety margin). At 228-task scale the list would
     * blow the budget, so we omit it and rely on selector-only instructions.
     * The model NEVER gets a prompt estimated over budget.
     */
    suspend fun answerTaskPlan(question: String, candidates: String, allowCreateHint: Boolean): Result<String> {
        if (!isAvailable()) {
            return Result.failure(RuntimeException("Local model is not installed."))
        }
        val modelPath = modelPathForBulkPlan()
        
        // Round-4k: fetch context window and compute budget.
        val profileId = profileIdForBulkPlan()
        val contextWindow = LiteRtLmBridge.contextForProfile(profileId)
        val maxPrompt = PromptFactory.maxPromptTokens(contextWindow)
        
        // Round-4l: includeCandidates ONLY when the estimated total fits the
        // budget AND the candidate count is <= 60. Count candidates from the
        // rendered lines ("T<n> | ..." each on its own line).
        val candidateCount = candidates.lines().count { it.trimStart().startsWith("T") && it.contains('|') }
        val promptWithCandidates = PromptFactory.taskPlan(question, candidates, allowCreateHint, includeCandidates = true)
        val tokensWithCandidates = PromptFactory.estimateTokens(promptWithCandidates)
        
        val useCandidates = tokensWithCandidates <= maxPrompt && candidateCount <= 60
        
        val prompt = if (useCandidates) {
            promptWithCandidates
        } else {
            // Selector-only prompt without candidate list.
            if (tokensWithCandidates > maxPrompt) {
                Log.i(TAG, "Bulk plan prompt over budget with candidates (est $tokensWithCandidates tokens > $maxPrompt max, $candidateCount candidates), switching to selector-only mode")
            } else {
                Log.i(TAG, "Bulk plan candidate count $candidateCount exceeds cap 60 (est $tokensWithCandidates tokens fits), switching to selector-only mode")
            }
            PromptFactory.taskPlan(question, candidates, allowCreateHint, includeCandidates = false)
        }
        
        val finalTokens = PromptFactory.estimateTokens(prompt)
        if (finalTokens > maxPrompt) {
            // Even the selector-only prompt is over budget — refuse honestly.
            Log.e(TAG, "Selector-only prompt still over budget (est $finalTokens tokens > $maxPrompt max)")
            return Result.failure(RuntimeException(
                "The prompt is too large for the local model's context window ($contextWindow tokens). " +
                "Try a more specific request or reduce the number of matching tasks."
            ))
        }
        
        Log.d(TAG, "Bulk plan prompt length=${prompt.length} chars, est $finalTokens tokens (max $maxPrompt), candidates=$candidateCount, includeCandidates=$useCandidates")

        // Round-23: GPU->CPU retry. On-device evidence (Sakura, Pixel 8 Pro,
        // Dec 26) showed the GPU backend degenerating bulk-plan output into
        // echoed fragments while the CPU route produced a clean JSON plan.
        // Contract:
        //  - attempt 1: pin "GPU"; parse; on a VALID plan return it (never
        //    retried). An honest zero-match plan (parsed JSON with empty ops,
        //    i.e. Invalid NO_OPS) also passes through un-retried — it parsed,
        //    the model just proposed nothing; the ViewModel surfaces it exactly
        //    as today (localized nothing-changed line),
        //  - attempt 2 (ONLY when attempt 1 is INVALID with a garbling code —
        //    NO_JSON / BAD_JSON / INVALID_PLAN — or the parser threw): pin
        //    "CPU" and retry the SAME prompt exactly once,
        //  - if the CPU output is also invalid (or the bridge itself fails),
        //    surface the same honest failure as today — nothing changes.
        // Engine-side parse uses BulkTaskPlanParser, the same single validation
        // point the ViewModel uses, so "garbled" here means "the ViewModel
        // would reject it too".
        val profileIdForGen = profileIdForBulkPlan()
        // Round-23: attempt 1 pins "GPU" explicitly (runPrompt's null backend
        // means the bridge's default order, which is not a clean GPU attempt).
        // If the GPU bridge itself fails, surface the honest failure as today.
        val gpuOutput = generateOnBackend(modelPath, prompt, profileIdForGen, "GPU")
        if (gpuOutput == null) {
            Log.e(TAG, "Bulk plan GPU request failed at bridge level")
            return Result.failure(RuntimeException("The local model failed to run on this device."))
        }
        val cleaned = cleanModelOutput(gpuOutput)
        if (cleaned.isBlank()) {
            return Result.failure(RuntimeException("The local model did not return a response."))
        }
        Log.d(TAG, "Bulk plan raw output (${cleaned.length} chars): ${cleaned.take(200)}")
        val gpuPlan = runCatching {
            com.charles.pocketassistant.ai.tasks.BulkTaskPlanParser.parse(cleaned)
        }.getOrNull()
        if (gpuPlan is com.charles.pocketassistant.ai.tasks.PlanResult.Valid) {
            return Result.success(cleaned)
        }
        if (gpuPlan is com.charles.pocketassistant.ai.tasks.PlanResult.Invalid &&
            gpuPlan.code == com.charles.pocketassistant.ai.tasks.PlanReason.NO_OPS
        ) {
            // Round-23: honest zero-match — the JSON parsed fine, the model
            // just proposed no operations ("if nothing matches, say so in
            // 'reply' and return ops: []"). This is NOT garbling: pass the
            // cleaned text through and let the ViewModel surface it exactly
            // as today (localized nothing-changed line). Never retry it.
            Log.i(TAG, "Bulk plan GPU output is an honest zero-match (NO_OPS); passing through without retry")
            return Result.success(cleaned)
        }
        if (gpuPlan == null) {
            // Parser threw unexpectedly — fall through to the CPU retry as a
            // safety net; the CPU parse below decides the outcome.
            Log.w(TAG, "Bulk plan GPU output parse threw unexpectedly, trying CPU once")
        } else {
            Log.w(TAG, "Bulk plan GPU output invalid (${(gpuPlan as com.charles.pocketassistant.ai.tasks.PlanResult.Invalid).code}), retrying same prompt once on CPU")
        }

        // Exactly one retry, pinned to CPU, same prompt.
        val cpuOutput = generateOnBackend(modelPath, prompt, profileIdForGen, "CPU")
        if (cpuOutput == null) {
            Log.e(TAG, "Bulk plan CPU retry failed at bridge level; surfacing original GPU failure")
            return Result.failure(RuntimeException(bulkPlanFailureMessage(gpuPlan)))
        }
        val cpuCleaned = cleanModelOutput(cpuOutput)
        if (cpuCleaned.isBlank()) {
            Log.w(TAG, "Bulk plan CPU retry returned blank output; surfacing original GPU failure")
            return Result.failure(RuntimeException(bulkPlanFailureMessage(gpuPlan)))
        }
        Log.d(TAG, "Bulk plan CPU retry output (${cpuCleaned.length} chars): ${cpuCleaned.take(200)}")
        val cpuPlan = runCatching {
            com.charles.pocketassistant.ai.tasks.BulkTaskPlanParser.parse(cpuCleaned)
        }.getOrNull()
        return when {
            cpuPlan is com.charles.pocketassistant.ai.tasks.PlanResult.Valid -> Result.success(cpuCleaned)
            cpuPlan is com.charles.pocketassistant.ai.tasks.PlanResult.Invalid &&
                cpuPlan.code == com.charles.pocketassistant.ai.tasks.PlanReason.NO_OPS -> {
                // CPU also answered with an honest zero-match: pass it through
                // (the ViewModel posts the localized nothing-changed line).
                // The single retry is spent either way — no further attempts.
                Log.i(TAG, "Bulk plan CPU retry is an honest zero-match (NO_OPS); passing through")
                Result.success(cpuCleaned)
            }
            else -> {
                Log.e(TAG, "Bulk plan CPU retry also invalid; surfacing honest failure")
                Result.failure(RuntimeException(bulkPlanFailureMessage(cpuPlan ?: gpuPlan)))
            }
        }
    }

    /**
     * Round-23: the honest failure message for a rejected bulk plan. When both
     * attempts were invalid, the message names both backends so the user knows
     * the retry already happened.
     */
    private fun bulkPlanFailureMessage(plan: com.charles.pocketassistant.ai.tasks.PlanResult?): String {
        val message = when (plan) {
            is com.charles.pocketassistant.ai.tasks.PlanResult.Invalid -> plan.message
            else -> "the local model did not return a valid plan"
        }
        return "The local model could not produce a valid bulk plan after one CPU retry. $message"
    }

    /**
     * Round-4h: diagnostic matrix self-test, run from Settings.
     *
     * Routes isolate the suspected causes of the 4b "canned greeting for every
     * prompt" failure:
     *  - Route A: official pattern (systemInstruction in ConversationConfig) on GPU
     *  - Route B: official pattern on CPU (pin backend)
     *  - Route C: fully default config (createConversation$default) on default backend order
     *  - Route D: current legacy route (null systemInstruction), comparison only
     *
     * Short-circuit: run A first; on full pass return immediately (healthy fast path).
     * Else run B, C, then D only if A/B/C did not fully pass. Each route resets the
     * engine to start from a clean state.
     *
     * Every summary line reports currentBackend() (what actually ran), not the
     * requested backend. Summary contains "Local model OK" when at least one route
     * fully passes (androidTest GemmaLocalModelEngineTest expects this string).
     *
     * Returns a readable Settings message; raw exceptions go to logcat only.
     */
    suspend fun selfTest(): String {
        if (!isAvailable()) {
            return "Local model is not installed."
        }
        val modelPath = localModelManager!!.modelFile().absolutePath
        val profileId = runCatching { localModelManager!!.settings.first().selectedLocalModelId }.getOrNull()
        val contextWindow = LiteRtLmBridge.contextForProfile(profileId)
        val prompts = listOf(
            SelfTestPrompt(
                id = "ready",
                prompt = "Reply with exactly: READY",
                check = { raw -> sanityCheckReady(raw) }
            ),
            SelfTestPrompt(
                id = "number",
                prompt = "What is 2 plus 2? Answer with just the number.",
                check = { raw -> sanityCheckNumber(raw) }
            ),
            SelfTestPrompt(
                id = "json",
                prompt = "Reply with exactly this JSON: {\"ok\":true}",
                check = { raw -> sanityCheckJson(raw) }
            ),
            // Round-18: bulk-plan probe. The bulk selector path is the most
            // fragile output path (schema echo, thinking leaks); this exercises
            // the real prompt + parser end to end. Prompt asks for T2.
            SelfTestPrompt(
                id = "bulkplan",
                prompt = PromptFactory.taskPlan(
                    question = "Mark the rent task as done. Candidates:\n$BULK_SELFTEST_CANDIDATES",
                    candidates = BULK_SELFTEST_CANDIDATES,
                    allowCreateHint = false,
                    includeCandidates = true
                ),
                check = { raw -> sanityCheckBulkPlan(raw) }
            )
        )

        val routeResults = mutableListOf<RouteResult>()

        // Route A: official pattern on GPU. Short-circuit on full pass.
        Log.i("LocalLlmSelfTest", "=== Route A: official pattern GPU ===")
        val aResults = runSelfTestRoute("A", modelPath, profileId, prompts, backendName = "GPU")
        val aBackend = runCatching { liteRtLmBridge!!.currentBackend() }.getOrElse { "?" }
        routeResults += RouteResult("A", "official", aBackend, aResults)
        if (aResults.all { it.passed }) {
            return summarizeRoutes(routeResults, contextWindow, "A")
        }

        // Route B: official pattern on CPU. Short-circuit on full pass.
        Log.i("LocalLlmSelfTest", "=== Route B: official pattern CPU ===")
        val bResults = runSelfTestRoute("B", modelPath, profileId, prompts, backendName = "CPU")
        val bBackend = runCatching { liteRtLmBridge!!.currentBackend() }.getOrElse { "?" }
        routeResults += RouteResult("B", "official", bBackend, bResults)
        if (bResults.all { it.passed }) {
            return summarizeRoutes(routeResults, contextWindow, "B")
        }

        // Route C: fully default config on default backend order. Short-circuit on full pass.
        Log.i("LocalLlmSelfTest", "=== Route C: default config, default backend ===")
        val cResults = runSelfTestRoute("C", modelPath, profileId, prompts, backendName = null, useDefaultConfig = true)
        val cBackend = runCatching { liteRtLmBridge!!.currentBackend() }.getOrElse { "?" }
        routeResults += RouteResult("C", "default", cBackend, cResults)
        if (cResults.all { it.passed }) {
            return summarizeRoutes(routeResults, contextWindow, "C")
        }

        // Route D: legacy route (null systemInstruction), comparison only.
        // Run only if A/B/C did not fully pass.
        Log.i("LocalLlmSelfTest", "=== Route D: legacy route, default backend ===")
        val dResults = runSelfTestRoute("D", modelPath, profileId, prompts, backendName = null, useLegacyRoute = true)
        val dBackend = runCatching { liteRtLmBridge!!.currentBackend() }.getOrElse { "?" }
        routeResults += RouteResult("D", "legacy", dBackend, dResults)

        return summarizeRoutes(routeResults, contextWindow, null)
    }

    private data class RouteResult(
        val routeId: String,
        val pattern: String,
        /** Actual backend the runtime reported after the route ran (not the requested one). */
        val actualBackend: String,
        val results: List<SelfTestResult>
    )

    private data class SelfTestPrompt(
        val id: String,
        val prompt: String,
        val check: (String) -> Boolean
    )

    private data class SelfTestResult(
        val id: String,
        val prompt: String,
        val rawOutput: String,
        val passed: Boolean,
        val elapsedMs: Long,
        /** Exception class+message when the call threw; null on success. */
        val errorDetail: String? = null
    )

    /**
     * Run one self-test route: every prompt gets a FRESH conversation
     * (bridge.generate creates one per call, so state cannot leak between the
     * three probes — the 4b "greeting for everything" failure mode is exactly a
     * state/role problem).
     *
     * [backendName] pins the backend ("GPU"/"CPU") or null for default order.
     * [useDefaultConfig] uses generateDefault (fully default ConversationConfig).
     * [useLegacyRoute] uses the legacy generate() (null systemInstruction).
     */
    private suspend fun runSelfTestRoute(
        routeId: String,
        modelPath: String,
        profileId: String?,
        prompts: List<SelfTestPrompt>,
        backendName: String?,
        useDefaultConfig: Boolean = false,
        useLegacyRoute: Boolean = false
    ): List<SelfTestResult> {
        val tag = "LocalLlmSelfTest"
        // Reset engine to start from clean state (ensures backend switch actually happens).
        liteRtLmBridge!!.resetEngine()
        val results = mutableListOf<SelfTestResult>()
        for (spec in prompts) {
            val startedAt = System.currentTimeMillis()
            val outcome = runCatching {
                when {
                    useDefaultConfig -> liteRtLmBridge!!.generateDefault(modelPath, spec.prompt, profileId, backendName)
                    useLegacyRoute -> liteRtLmBridge!!.generate(modelPath, spec.prompt, profileId, backendName)
                    else -> liteRtLmBridge!!.generateOfficial(modelPath, spec.prompt, profileId, backendName)
                }
            }
            val raw = outcome.getOrNull().orEmpty()
            val elapsed = System.currentTimeMillis() - startedAt
            val passed = outcome.isSuccess && spec.check(cleanModelOutput(raw))
            val backend = runCatching { liteRtLmBridge!!.currentBackend() }.getOrElse { "?" }
            // Capture exception class+message for honest failure reporting.
            val errorDetail = outcome.exceptionOrNull()?.let { e ->
                "${e::class.java.simpleName}: ${e.message?.take(80)}"
            }
            // Grep-able single line per prompt: route, tag, backend, profile, prompt, raw output, verdict.
            Log.i(
                tag,
                "route=$routeId prompt=${spec.id} backend=$backend profile=$profileId " +
                    "context=${LiteRtLmBridge.contextForProfile(profileId)} " +
                    "promptLength=${spec.prompt.length} raw=\"${raw.replace("\n", " ").take(120)}\" " +
                    "elapsedMs=$elapsed passed=$passed" +
                    (errorDetail?.let { " error=$it" } ?: "")
            )
            outcome.exceptionOrNull()?.let { Log.e(tag, "route=$routeId prompt=${spec.id} failed", it) }
            results += SelfTestResult(spec.id, spec.prompt, raw, passed, elapsed, errorDetail)
        }
        return results
    }

    /**
     * Summarize the routes. On at least one full pass, return "Local model OK"
     * (androidTest expects this). Otherwise report failure with full matrix details.
     *
     * Every backend label is the ACTUAL backend the runtime reported after the
     * route ran (via currentBackend()), not the requested one. Failing prompts
     * show the exception class+message, not just raw output. The summary includes
     * the runtime version for traceability.
     *
     * [passingRoute] is the route that fully passed (for short-circuit cases).
     */
    private fun summarizeRoutes(
        routes: List<RouteResult>,
        contextWindow: Int,
        passingRoute: String?
    ): String {
        val summary = StringBuilder()
        val runtimeVersion = LiteRtLmBridge.RUNTIME_VERSION

        if (passingRoute != null) {
            // At least one route fully passed — healthy fast path.
            val route = routes.first { it.routeId == passingRoute }
            summary.append("Local model OK")
            summary.append(" (route $passingRoute: ${route.pattern} on ${route.actualBackend})")
            if (contextWindow > 0) summary.append(", context $contextWindow")
            summary.append(": all ${route.results.size} prompts passed")
            summary.append(", runtime $runtimeVersion")
        } else {
            // No route fully passed — report failure with full matrix.
            summary.append("Local model FAILED")
            val passingRoutes = routes.filter { it.results.all { r -> r.passed } }
            if (passingRoutes.isNotEmpty()) {
                // This shouldn't happen with short-circuit logic, but be defensive.
                val firstPassing = passingRoutes.first()
                summary.append(" (route ${firstPassing.routeId} passed unexpectedly)")
            } else {
                summary.append(" (no route fully passed)")
            }
            if (contextWindow > 0) summary.append(", context $contextWindow")
            summary.append(", runtime $runtimeVersion")
            summary.append(". Matrix:")
            for (route in routes) {
                val passed = route.results.count { it.passed }
                summary.append(" ${route.routeId}=${route.pattern}/${route.actualBackend}: $passed/${route.results.size}")
                val failing = route.results.filter { !it.passed }
                if (failing.isNotEmpty()) {
                    val details = failing.joinToString("; ") {
                        val errorPart = it.errorDetail?.let { err -> " [$err]" } ?: ""
                        "${it.id} -> \"${it.rawOutput.take(60)}\"$errorPart"
                    }
                    summary.append(" failing: $details")
                }
            }
        }

        Log.i(TAG, "Self-test summary: $summary")
        return summary.toString()
    }

    /**
     * Check if extraction result is too low-quality to accept.
     */
    private fun isLowQualityExtraction(result: AiExtractionResult, inputText: String): Boolean {
        // Classification is unknown and summary is very short
        if (result.classification == "unknown" && result.summary.length < 30) return true
        // Summary is just raw JSON that leaked through
        if (result.summary.trimStart().startsWith("{")) return true
        // Input has dollar signs but no amounts were extracted
        if (inputText.contains("$") && result.entities.amounts.isEmpty()
            && result.billInfo.amount.isBlank()) return true
        // Input has dates but none were extracted
        val hasDateWords = listOf("due", "jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec", "/202")
            .any { inputText.lowercase().contains(it) }
        if (hasDateWords && result.entities.dates.isEmpty()
            && result.billInfo.dueDate.isBlank()
            && result.appointmentInfo.date.isBlank()) return true
        return false
    }

    private suspend fun runPrompt(modelPath: String, prompt: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            // Round-4c: the bridge needs the selected profile id to size the context
            // window. All profiles share one filename, so the path alone cannot tell them apart.
            val profileId = runCatching { localModelManager!!.settings.first().selectedLocalModelId }.getOrNull()
            // Round-4h: switch to generateOfficial (official pattern with systemInstruction).
            // Fall back to legacy generate() if the official pattern fails.
            runCatching {
                liteRtLmBridge!!.generateOfficial(modelPath, prompt, profileId, null)
            }.getOrElse { officialError ->
                Log.w(TAG, "Official pattern failed, falling back to legacy", officialError)
                liteRtLmBridge!!.generate(modelPath, prompt, profileId)
            }
        }
    }

    /**
     * Round-23: the seam the GPU->CPU bulk-plan retry goes through. Generates
     * with an explicit backend pin ("GPU" or "CPU"); returns null when the
     * bridge itself fails (as opposed to returning garbled text). Overridable
     * so unit tests can script fake generations without native LiteRT libs.
     */
    protected open suspend fun generateOnBackend(
        modelPath: String,
        prompt: String,
        profileId: String?,
        backendName: String,
    ): String? = withContext(Dispatchers.IO) {
        val result = runCatching {
            liteRtLmBridge!!.generateOfficial(modelPath, prompt, profileId, backendName)
        }.getOrNull()
        if (result == null) {
            Log.w(TAG, "generateOfficial($backendName) failed or returned no output")
        }
        result
    }

    /**
     * Round-23: seam for unit tests to provide a model path without a real
     * LocalModelManager. Returns a fake path in test mode.
     */
    protected open fun modelPathForBulkPlan(): String {
        return localModelManager!!.modelFile().absolutePath
    }

    /**
     * Round-23: seam for unit tests to provide a profile ID without a real
     * LocalModelManager. Returns null in test mode.
     */
    protected open suspend fun profileIdForBulkPlan(): String? {
        return runCatching { localModelManager!!.settings.first().selectedLocalModelId }.getOrNull()
    }

    private fun readableFailure(error: Throwable): String {
        val detail = error.message?.trim().orEmpty()
        return if (detail.isBlank()) {
            "Local model failed to run on this device."
        } else {
            "Local model failed: $detail"
        }
    }

    private fun cleanModelOutput(raw: String): String {
        val withoutThinking = raw.replace(Regex("(?is)<think>.*?</think>"), " ").trim()
        val unfenced = Regex("(?is)^```(?:json)?\\s*(.*?)\\s*```$")
            .matchEntire(withoutThinking)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
            ?: withoutThinking
        return unfenced
            .replace("\r", "")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }
}
