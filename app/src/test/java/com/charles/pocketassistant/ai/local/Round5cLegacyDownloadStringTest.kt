package com.charles.pocketassistant.ai.local

import org.junit.Assert.*
import org.junit.Test

/**
 * Round 5c defect 3: legacy installs persisted the raw English
 * "<displayName> downloaded successfully." string with resId=0.
 * The UI layer must detect this pattern and show the localized
 * resource instead. Unknown stored strings show as-is.
 */
class Round5cLegacyDownloadStringTest {

    /**
     * Replicates the detection logic from SettingsViewModel / OnboardingViewModel
     * so we can test it without Android framework.
     */
    private fun detectLegacyDownloadProfile(message: String): String? {
        if (message.isBlank()) return null
        return ModelConfig.profiles.firstOrNull { profile ->
            message == "${profile.displayName} downloaded successfully."
        }?.displayName
    }

    @Test
    fun `detects legacy English download success for Qwen3 0_6B`() {
        val result = detectLegacyDownloadProfile("Qwen3 0.6B downloaded successfully.")
        assertEquals("Qwen3 0.6B", result)
    }

    @Test
    fun `detects legacy English download success for Qwen 2_5 1_5B`() {
        val result = detectLegacyDownloadProfile("Qwen 2.5 1.5B Instruct downloaded successfully.")
        assertEquals("Qwen 2.5 1.5B Instruct", result)
    }

    @Test
    fun `detects legacy English download success for Gemma 4 E2B`() {
        val result = detectLegacyDownloadProfile("Gemma 4 E2B IT downloaded successfully.")
        assertEquals("Gemma 4 E2B IT", result)
    }

    @Test
    fun `detects legacy English download success for Gemma 4 E4B`() {
        val result = detectLegacyDownloadProfile("Gemma 4 E4B IT downloaded successfully.")
        assertEquals("Gemma 4 E4B IT", result)
    }

    @Test
    fun `detects legacy English download success for Gemma 3n E2B`() {
        val result = detectLegacyDownloadProfile("Gemma 3n E2B downloaded successfully.")
        assertEquals("Gemma 3n E2B", result)
    }

    @Test
    fun `does not detect unknown download message`() {
        val result = detectLegacyDownloadProfile("Some other message happened.")
        assertNull(result)
    }

    @Test
    fun `does not detect blank message`() {
        val result = detectLegacyDownloadProfile("")
        assertNull(result)
    }

    @Test
    fun `does not detect partial match`() {
        // Missing the trailing period
        val result = detectLegacyDownloadProfile("Qwen3 0.6B downloaded successfully")
        assertNull(result)
    }

    @Test
    fun `does not detect wrong suffix`() {
        val result = detectLegacyDownloadProfile("Qwen3 0.6B downloaded failed.")
        assertNull(result)
    }

    @Test
    fun `all profiles have a legacy pattern that can be detected`() {
        for (profile in ModelConfig.profiles) {
            val legacyMessage = "${profile.displayName} downloaded successfully."
            val detected = detectLegacyDownloadProfile(legacyMessage)
            assertEquals(
                "Profile ${profile.id} legacy message should be detected",
                profile.displayName,
                detected
            )
        }
    }
}