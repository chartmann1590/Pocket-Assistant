package com.charles.pocketassistant.ai.local;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Round-4d self-test sanity checker.
 *
 * LocalLlmEngine.selfTest() runs three tiny prompts and validates each answer
 * with the @JvmStatic sanityCheckReady / sanityCheckNumber / sanityCheckJson
 * functions pinned here. The 4b device symptom was that EVERY prompt returned
 * the same 22-character Chinese greeting "你好！有什么我可以帮你的吗？"; the
 * greeting-shape rejection cases below are what make the diagnostic convict
 * that failure instead of passing it.
 */
public class SelfTestSanityTest {

    private static final String GREETING = "你好！有什么我可以帮你的吗？";

    // ------------------------------------------------------------------
    // READY prompt
    // ------------------------------------------------------------------

    @Test
    public void readyAcceptsExactReady() {
        assertTrue(LocalLlmEngine.sanityCheckReady("READY"));
    }

    @Test
    public void readyAcceptsReadyWithTrailingNoise() {
        assertTrue(LocalLlmEngine.sanityCheckReady("READY."));
        assertTrue(LocalLlmEngine.sanityCheckReady("READY!"));
    }

    @Test
    public void readyRejectsGreetingShape() {
        // The exact 4b symptom: greeting instead of READY.
        assertFalse(LocalLlmEngine.sanityCheckReady(GREETING));
    }

    @Test
    public void readyRejectsWrongOrEmpty() {
        assertFalse(LocalLlmEngine.sanityCheckReady("OK"));
        assertFalse(LocalLlmEngine.sanityCheckReady(""));
        assertFalse(LocalLlmEngine.sanityCheckReady(null));
    }

    // ------------------------------------------------------------------
    // NUMBER prompt (2 + 2)
    // ------------------------------------------------------------------

    @Test
    public void numberAcceptsStandaloneFour() {
        assertTrue(LocalLlmEngine.sanityCheckNumber("4"));
        assertTrue(LocalLlmEngine.sanityCheckNumber(" 4 "));
        assertTrue(LocalLlmEngine.sanityCheckNumber("4."));
    }

    @Test
    public void numberRejectsGreetingShape() {
        assertFalse(LocalLlmEngine.sanityCheckNumber(GREETING));
    }

    @Test
    public void numberRejectsWrongOrEmbedded() {
        assertFalse(LocalLlmEngine.sanityCheckNumber("5"));
        assertFalse(LocalLlmEngine.sanityCheckNumber(""));
        assertFalse(LocalLlmEngine.sanityCheckNumber(null));
        // "42" must NOT pass (embedded digit); "The answer is 4" DOES pass —
        // the engine intentionally accepts a standalone 4 in a sentence.
        assertFalse(LocalLlmEngine.sanityCheckNumber("42"));
        assertTrue(LocalLlmEngine.sanityCheckNumber("The answer is 4"));
    }

    // ------------------------------------------------------------------
    // JSON prompt
    // ------------------------------------------------------------------

    @Test
    public void jsonAcceptsObject() {
        assertTrue(LocalLlmEngine.sanityCheckJson("{\"ok\":true}"));
        assertTrue(LocalLlmEngine.sanityCheckJson("  {\"ok\": true}  "));
    }

    @Test
    public void jsonRejectsGreetingShape() {
        assertFalse(LocalLlmEngine.sanityCheckJson(GREETING));
    }

    @Test
    public void jsonRejectsNonJson() {
        assertFalse(LocalLlmEngine.sanityCheckJson("true is ok"));
        assertFalse(LocalLlmEngine.sanityCheckJson(""));
        assertFalse(LocalLlmEngine.sanityCheckJson(null));
    }
}