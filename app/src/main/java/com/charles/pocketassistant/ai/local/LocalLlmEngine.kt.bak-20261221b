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
class LocalLlmEngine @Inject constructor(
    private val localModelManager: LocalModelManager,
    private val parser: AiJsonParser,
    private val liteRtLmBridge: LiteRtLmBridge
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
    }

    fun isAvailable(): Boolean = localModelManager.isModelInstalled()

    suspend fun summarizeAndExtract(text: String): AiExtractionResult {
        if (!isAvailable()) {
            return AiExtractionResult(summary = "Local model is not installed.", classification = "unknown")
        }
        val modelPath = localModelManager.modelFile().absolutePath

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
        val modelPath = localModelManager.modelFile().absolutePath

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
     */
    suspend fun answerTaskPlan(question: String, candidates: String, allowCreateHint: Boolean): Result<String> {
        if (!isAvailable()) {
            return Result.failure(RuntimeException("Local model is not installed."))
        }
        val modelPath = localModelManager.modelFile().absolutePath
        val prompt = PromptFactory.taskPlan(question, candidates, allowCreateHint)
        Log.d(TAG, "Bulk plan prompt length=${prompt.length}")
        val output = runPrompt(modelPath, prompt).getOrElse { error ->
            Log.e(TAG, "Bulk plan request failed", error)
            return Result.failure(RuntimeException(readableFailure(error)))
        }
        val cleaned = cleanModelOutput(output)
        if (cleaned.isBlank()) {
            return Result.failure(RuntimeException("The local model did not return a response."))
        }
        Log.d(TAG, "Bulk plan raw output (${cleaned.length} chars): ${cleaned.take(200)}")
        return Result.success(cleaned)
    }

    /**
     * Round-4d: three-prompt self-test diagnostic, run from Settings.
     *
     * Each prompt gets a fresh conversation (bridge.generate already creates one
     * per call), a sanity check on the raw output, and a grep-able log line with
     * backend / profile / context / prompt length / raw output / elapsed.
     * If the GPU attempt fails or every sanity check fails, the CPU backend is
     * probed automatically. The greeting shape "你好！有什么我可以帮你的吗？"
     * (the exact 4b device output for EVERY prompt) MUST fail the checks — that
     * is what proves the model is not actually reasoning.
     *
     * Returns a readable Settings message; raw exceptions go to logcat only.
     */
    suspend fun selfTest(): String {
        if (!isAvailable()) {
            return "Local model is not installed."
        }
        val modelPath = localModelManager.modelFile().absolutePath
        val profileId = runCatching { localModelManager.settings.first().selectedLocalModelId }.getOrNull()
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
            )
        )

        // Pass 1: try the bridge's default backend (GPU first, CPU fallback is
        // inside the bridge; but if the model answers with the canned greeting
        // the checks fail — that is the failure we must convict).
        var results = runSelfTestPass(modelPath, profileId, prompts)
        var backendUsed = liteRtLmBridge.currentBackend().ifBlank { "unknown" }
        var failedChecks = results.count { !it.passed }

        // GPU failure or all checks failed -> auto-probe CPU explicitly.
        if (backendUsed.contains("GPU") && failedChecks > 0) {
            Log.w(TAG, "Self-test GPU pass failed ($failedChecks/${prompts.size}); probing CPU")
            val cpuResults = runSelfTestPass(modelPath, profileId, prompts, forceBackend = "CPU")
            backendUsed = "CPU"
            results = cpuResults
            failedChecks = results.count { !it.passed }
        }

        val passed = results.filter { it.passed }
        val summary = StringBuilder()
        summary.append("Self-test on $backendUsed")
        if (contextWindow > 0) summary.append(" (context $contextWindow)")
        summary.append(": ")
        if (failedChecks == 0) {
            summary.append("all ${results.size} prompts passed")
        } else {
            summary.append("${passed.size}/${results.size} passed")
        }
        if (failedChecks > 0) {
            val failing = results.filter { !it.passed }.joinToString("; ") {
                "${it.id} -> \"${it.rawOutput.take(60)}\""
            }
            summary.append(". Failing: $failing")
        }
        Log.i(TAG, "Self-test summary: $summary (backend=$backendUsed context=$contextWindow)")
        return summary.toString()
    }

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
        val elapsedMs: Long
    )

    /**
     * One pass of the self-test: every prompt gets a FRESH conversation
     * (bridge.generate creates one per call, so state cannot leak between the
     * three probes — the 4b "greeting for everything" failure mode is exactly a
     * state/role problem). If [forceBackend] is set, only that backend is
     * tried.
     */
    private suspend fun runSelfTestPass(
        modelPath: String,
        profileId: String?,
        prompts: List<SelfTestPrompt>,
        forceBackend: String? = null
    ): List<SelfTestResult> {
        val tag = "LocalLlmSelfTest"
        val results = mutableListOf<SelfTestResult>()
        for (spec in prompts) {
            val startedAt = System.currentTimeMillis()
            val outcome = runCatching {
                if (forceBackend != null) {
                    liteRtLmBridge.generate(modelPath, spec.prompt, profileId, forceBackend)
                } else {
                    liteRtLmBridge.generate(modelPath, spec.prompt, profileId)
                }
            }
            val raw = outcome.getOrNull().orEmpty()
            val elapsed = System.currentTimeMillis() - startedAt
            val passed = outcome.isSuccess && spec.check(cleanModelOutput(raw))
            val backend = runCatching { liteRtLmBridge.currentBackend() }.getOrElse { "?" }
            // Grep-able single line per prompt: tag, backend, profile, prompt, raw output, verdict.
            Log.i(
                tag,
                "prompt=${spec.id} backend=$backend profile=$profileId " +
                    "context=${LiteRtLmBridge.contextForProfile(profileId)} " +
                    "promptLength=${spec.prompt.length} raw=\"${raw.replace("\n", " ").take(120)}\" " +
                    "elapsedMs=$elapsed passed=$passed"
            )
            outcome.exceptionOrNull()?.let { Log.e(tag, "prompt=${spec.id} failed", it) }
            results += SelfTestResult(spec.id, spec.prompt, raw, passed, elapsed)
        }
        return results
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
            val profileId = runCatching { localModelManager.settings.first().selectedLocalModelId }.getOrNull()
            liteRtLmBridge.generate(modelPath, prompt, profileId)
        }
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
