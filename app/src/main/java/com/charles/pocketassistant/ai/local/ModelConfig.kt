package com.charles.pocketassistant.ai.local

data class LocalModelProfile(
    val id: String,
    val tierLabel: String,
    val tierLabelResId: Int = 0,
    val displayName: String,
    val shortDescription: String,
    val remoteUrl: String,
    val modelSizeMb: Int,
    val requiredFreeSpaceMb: Int,
    val requiresAuthToken: Boolean,
    val repoUrl: String,
    val tokenHelpText: String,
    // Round-4c: context window the .litertlm artifact was exported with.
    // Fed to LiteRT-LM EngineConfig so the bridge never guesses a size.
    val contextWindowTokens: Int,
    // Round-4i: minimum LiteRT-LM runtime version this profile is known to
    // work with. Per model cards: Qwen3-0.6B explicitly requires LiteRT-LM
    // 0.18.0+; Qwen2.5-1.5B is supported from 0.18.0; the Gemma-4 and
    // Gemma-3n cards state no explicit floor (they work on anything recent).
    // The app pins runtime 0.21.0, which clears every floor.
    val minRuntimeVersion: String = "0.18.0"
)

object ModelConfig {
    const val version = "preview"
    const val expectedChecksumSha256 = ""
    const val localFilename = "active_local_model.litertlm"
    const val wifiRecommended = true

    val profiles: List<LocalModelProfile> = listOf(
        LocalModelProfile(
            id = "qwen3_0_6b",
            tierLabel = "Lightweight",
            tierLabelResId = com.charles.pocketassistant.R.string.model_tier_lightweight,
            displayName = "Qwen3 0.6B",
            shortDescription = "Fastest and easiest install. Best default for small downloads and lower-RAM phones.",
            // Round-18: pinned to the 2026-10-13 republish (commit a6e678a, the
            // metadata-update revision that carries the thinking channel). The
            // bridge disables thinking explicitly for this profile, so the
            // pinned revision + explicit ThinkingConfig(false,0) together make
            // the install reproducible. main would re-break silently on the
            // next upstream republish.
            remoteUrl = "https://huggingface.co/litert-community/Qwen3-0.6B/resolve/a6e678a/Qwen3-0.6B.litertlm",
            modelSizeMb = 586,
            requiredFreeSpaceMb = 1200,
            requiresAuthToken = false,
            repoUrl = "https://huggingface.co/litert-community/Qwen3-0.6B",
            tokenHelpText = "No Hugging Face token is required for this model.",
            contextWindowTokens = 4096
        ),
        LocalModelProfile(
            id = "qwen25_1_5b_instruct",
            tierLabel = "Medium",
            tierLabelResId = com.charles.pocketassistant.R.string.model_tier_medium,
            displayName = "Qwen 2.5 1.5B Instruct",
            shortDescription = "Better answer quality than the lightweight option while still fitting comfortably on a phone.",
            // Round-18: pinned to the 2026-10-11 republish (commit bd47201-era
            // metadata update). Same rationale as qwen3_0_6b: reproducible
            // install, immune to the next silent republish.
            remoteUrl = "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/8768ea4/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm",
            modelSizeMb = 1524,
            requiredFreeSpaceMb = 2600,
            requiresAuthToken = false,
            repoUrl = "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct",
            tokenHelpText = "No Hugging Face token is required for this model.",
            contextWindowTokens = 4096
        ),
        LocalModelProfile(
            id = "gemma4_e2b",
            tierLabel = "Gemma 4 E2B",
            displayName = "Gemma 4 E2B IT",
            shortDescription = "Google Gemma 4 in a phone-friendly size. Official LiteRT-LM build from the LiteRT community hub—no Hugging Face token.",
            remoteUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
            modelSizeMb = 2464,
            requiredFreeSpaceMb = 4000,
            requiresAuthToken = false,
            repoUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm",
            tokenHelpText = "No Hugging Face token is required for this model.",
            contextWindowTokens = 8192
        ),
        LocalModelProfile(
            id = "gemma4_e4b",
            tierLabel = "Gemma 4 E4B",
            displayName = "Gemma 4 E4B IT",
            shortDescription = "Larger Gemma 4 variant for better quality when you have more storage and RAM. Official LiteRT-LM build—no Hugging Face token.",
            remoteUrl = "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/main/gemma-4-E4B-it.litertlm",
            modelSizeMb = 3487,
            requiredFreeSpaceMb = 5500,
            requiresAuthToken = false,
            repoUrl = "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm",
            tokenHelpText = "No Hugging Face token is required for this model.",
            contextWindowTokens = 8192
        ),
        LocalModelProfile(
            id = "gemma3n_e2b",
            tierLabel = "Heavy",
            tierLabelResId = com.charles.pocketassistant.R.string.model_tier_heavy,
            displayName = "Gemma 3n E2B",
            shortDescription = "Most capable on-device option here. Largest download and requires a Hugging Face token with Gemma access.",
            remoteUrl = "https://huggingface.co/google/gemma-3n-E2B-it-litert-lm/resolve/main/gemma-3n-E2B-it-int4.litertlm",
            modelSizeMb = 3487,
            requiredFreeSpaceMb = 5500,
            requiresAuthToken = true,
            repoUrl = "https://huggingface.co/google/gemma-3n-E2B-it-litert-lm",
            tokenHelpText = "Requires a Hugging Face token with Gemma gated-model access.",
            contextWindowTokens = 8192
        )
    )

    val defaultProfile: LocalModelProfile = profiles.first()

    fun profileFor(id: String?): LocalModelProfile = profiles.firstOrNull { it.id == id } ?: defaultProfile

    /**
     * Round-4i: true when the running LiteRT-LM runtime meets [profile]'s
     * documented minimum. String comparison is safe here because the two
     * strings are always the same shape ("MAJOR.MINOR.PATCH").
     */
    fun runtimeMeetsMinimum(profile: LocalModelProfile, runtimeVersion: String): Boolean {
        val required = profile.minRuntimeVersion.split(".").map { it.toIntOrNull() ?: 0 }
        val actual = runtimeVersion.split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until 3) {
            val a = actual.getOrElse(i) { 0 }
            val r = required.getOrElse(i) { 0 }
            if (a > r) return true
            if (a < r) return false
        }
        return true
    }

    fun hasRemoteDownload(profile: LocalModelProfile): Boolean = profile.remoteUrl.isNotBlank()

    fun requiredFreeSpaceBytes(profile: LocalModelProfile): Long = profile.requiredFreeSpaceMb * 1024L * 1024L

    fun installActionLabel(profile: LocalModelProfile): String = "Download ${profile.tierLabel.lowercase()} model"

    fun formatSize(profile: LocalModelProfile): String {
        val mb = profile.modelSizeMb
        return if (mb >= 1024) {
            "%.1f GB".format(mb / 1024.0)
        } else {
            "$mb MB"
        }
    }

    fun installSummary(profile: LocalModelProfile, localizedTierLabel: String? = null): String = buildString {
        append(localizedTierLabel ?: profile.tierLabel)
        append(": ")
        append(profile.displayName)
        append(" in LiteRT-LM format for on-device use. ")
        append(profile.tokenHelpText)
    }
}
