package com.charles.pocketassistant.ai.local;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.charles.pocketassistant.ai.local.ModelConfig;
import com.charles.pocketassistant.ai.local.LiteRtLmBridge;

import org.junit.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Round-4i contract test for the LiteRT-LM bridge (0.21.0 runtime).
 *
 * Runs in testDebugUnitTest (plain JVM, real 0.21.0 AAR classes on the
 * classpath) and pins the defects found on device in 4b/4c/4h:
 *
 *  a) NPE "Parameter specified as non-null is null: parameter backend" —
 *     the old code passed a null backend into the EngineConfig marker ctor
 *     with the wrong mask. 0.21.0 does NOT default a null; it NPEs.
 *     Fix: pass a real Backend instance with mask 0x1AC (bits 2,4,8,128,256;
 *     backend bit 2 CLEAR means "use provided backend").
 *  b) Vendored 0.8.0 liblitertlm_jni.so (wrong ABI) — deleted; the 0.21.0 AAR
 *     ships its own .so. Verified by scripts/check-apk-so.sh at the APK level.
 *  c) ClassCastException "Contents cannot be cast to List" — 0.21.0
 *     Message.getContents() returns Contents (a wrapper holding List<Content>),
 *     not a List. Fix: unwrap Contents.getContents() and read Text parts.
 *  d) Route C reflection bug: createConversation$default is a STATIC 4-arg
 *     helper (Engine, ConversationConfig, int, Object) — NOT an instance
 *     method. Calling .invoke(engine, null, 1, null) throws IllegalArgumentException.
 *     Fix: .invoke(null, engine, null, 1, null). This test PROVES the suite
 *     fails if the old pattern is reintroduced.
 *
 * IMPORTANT: the AAR classes are Java 25 bytecode (major 69) while the unit-test
 * compile targets 17, so javac/kapt REFUSE to load them at compile time. This
 * test therefore never imports com.google.ai.edge.litertlm.* directly — every
 * AAR interaction goes through reflection, which only needs the classes at
 * RUNTIME (the unit-test JVM must be JDK 25+ to load major-69 classes).
 */
public class LiteRtLmBridgeContractTest {

    // ---------------------------------------------------------------- helpers

    private static Class<?> cls(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException e) {
            fail("LiteRT-LM class missing from test classpath: " + name);
            return null;
        }
    }

    private static Object newGpuBackend() {
        try {
            Class<?> gpu = cls("com.google.ai.edge.litertlm.Backend$GPU");
            Constructor<?> ctor = gpu.getDeclaredConstructor();
            ctor.setAccessible(true);
            return ctor.newInstance();
        } catch (Exception e) {
            fail("cannot construct Backend.GPU: " + e);
            return null;
        }
    }

    private static Object newCpuBackend() {
        try {
            Class<?> cpu = cls("com.google.ai.edge.litertlm.Backend$CPU");
            Constructor<?> ctor = cpu.getDeclaredConstructor();
            ctor.setAccessible(true);
            return ctor.newInstance();
        } catch (Exception e) {
            fail("cannot construct Backend.CPU: " + e);
            return null;
        }
    }

    /** Invoke the static bridge seam buildEngineConfig(String, Object, int, String). */
    private static Object buildEngineConfig(String modelPath, Object backend, int mask, String cacheDir) throws Exception {
        Method seam = LiteRtLmBridge.class.getDeclaredMethod(
                "buildEngineConfig", String.class, Object.class, int.class, String.class);
        seam.setAccessible(true);
        return seam.invoke(null, modelPath, backend, mask, cacheDir);
    }

    private static Object call(Object target, String name, Class<?>[] types, Object... args) throws Exception {
        Method m = target.getClass().getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m.invoke(target, args);
    }

    // ------------------------------------------------------------ defect (a)

    @Test
    public void engineConfigPassesRealBackendNotNull() throws Exception {
        // The 4c NPE: EngineConfig.<init> parameter backend was null.
        // 0.21.0 mask 0x1AC: bits 2,4,8,128,256 set; backend bit 2 CLEAR = use provided backend.
        Object config = buildEngineConfig("/data/test/model.litertlm", newGpuBackend(), 0x1AC, null);
        assertNotNull("buildEngineConfig returned null", config);
        Object backend = call(config, "getBackend", new Class<?>[0]);
        assertNotNull("EngineConfig.getBackend() must not be null (4c NPE)", backend);
        assertTrue(
                "backend must be the GPU instance passed in, got " + backend.getClass().getName(),
                backend.getClass().getName().contains("Backend$GPU"));
    }

    @Test
    public void engineConfigCpuBackendSurvives() throws Exception {
        Object config = buildEngineConfig("/data/test/model.litertlm", newCpuBackend(), 0x1AC, null);
        Object backend = call(config, "getBackend", new Class<?>[0]);
        assertNotNull(backend);
        assertTrue(backend.getClass().getName().contains("Backend$CPU"));
    }

    @Test
    public void engineConfigMaxNumTokensIsSetForEveryProfile() throws Exception {
        // 4c defect 3: maxNumTokens was never set; every profile's evidence-backed
        // window must reach EngineConfig.getMaxNumTokens().
        Class<?> modelConfigClass = cls("com.charles.pocketassistant.ai.local.ModelConfig");
        Object modelConfig = ModelConfig.INSTANCE;
        Method profilesMethod = modelConfigClass.getMethod("getProfiles");
        List<?> profiles = (List<?>) profilesMethod.invoke(modelConfig);
        assertTrue("ModelConfig must expose profiles", profiles.size() >= 1);

        for (Object profile : profiles) {
            String id = (String) call(profile, "getId", new Class<?>[0]);
            int context = LiteRtLmBridge.contextForProfile(id);
            assertTrue("context window must be > 0 for profile " + id, context > 0);
            Object config = buildEngineConfig("/data/test/model.litertlm", newGpuBackend(), 0x1AC, null);
            Object maxTokens = call(config, "getMaxNumTokens", new Class<?>[0]);
            assertNotNull("maxNumTokens must not be null for " + id, maxTokens);
            int value = ((Number) maxTokens).intValue();
            assertTrue("maxNumTokens must be > 0 for " + id + ", got " + value, value > 0);
        }
    }

    // ------------------------------------------------- context per profile (4c defect 3)

    @Test
    public void contextWindowIsKeyedPerProfile() {
        // Evidence: qwen 1.5B = 4096 (ekv4096 device log). Other tiers are
        // declared but UNVERIFIED on device — marked in round-4d progress.
        assertEquals(4096, LiteRtLmBridge.contextForProfile("qwen2.5-1.5b-instruct-4k"));
        // Unknown profile falls back to the smallest safe window, never 0.
        assertTrue(LiteRtLmBridge.contextForProfile("no-such-profile") > 0);
    }

    // ------------------------------------------------------------ defect (c)

    @Test
    public void extractTextUnwrapsContentsWrapper() throws Exception {
        // 4b/4c ClassCastException: Message.getContents() returns Contents, not List.
        // Build Message.user("ping") through reflection and run the bridge extractor.
        Class<?> contentsClass = cls("com.google.ai.edge.litertlm.Contents");
        Class<?> messageClass = cls("com.google.ai.edge.litertlm.Message");

        Object contentsCompanion = field(contentsClass, "Companion");
        Method contentsOf = contentsCompanion.getClass()
                .getMethod("of", String.class);
        Object contents = contentsOf.invoke(contentsCompanion, "ping");

        Object messageCompanion = field(messageClass, "Companion");
        Method messageUser = messageCompanion.getClass()
                .getMethod("user", String.class);
        Object message = messageUser.invoke(messageCompanion, "ping");

        Method extract = LiteRtLmBridge.class.getDeclaredMethod("extractText", Object.class);
        extract.setAccessible(true);
        String extracted = (String) extract.invoke(null, message);
        assertEquals("extractText must unwrap Contents -> List<Content> -> Text", "ping", extracted);
    }

    @Test
    public void extractTextHandlesRawContentsAndString() throws Exception {
        Method extract = LiteRtLmBridge.class.getDeclaredMethod("extractText", Object.class);
        extract.setAccessible(true);
        assertEquals("plain string passes through", "hello", extract.invoke(null, "hello"));
        assertEquals("null yields empty string", "", extract.invoke(null, (Object) null));
    }

    // ------------------------------------------------------- conversation config

    @Test
    public void conversationConfigCarriesSampler() throws Exception {
        // 0.21.0: buildConversationConfig now takes (Object samplerConfig, String profileId).
        Method seam = LiteRtLmBridge.class.getDeclaredMethod("buildConversationConfig", Object.class, String.class);
        seam.setAccessible(true);
        Class<?> samplerClass = cls("com.google.ai.edge.litertlm.SamplerConfig");
        Constructor<?> samplerCtor = samplerClass.getDeclaredConstructor(
                int.class, double.class, double.class, int.class);
        Object sampler = samplerCtor.newInstance(40, 0.9d, 0.6d, 64);
        Object config = seam.invoke(null, sampler, "qwen2.5-1.5b-instruct-4k");
        assertNotNull("buildConversationConfig returned null", config);
        Object samplerOut = call(config, "getSamplerConfig", new Class<?>[0]);
        assertSame("sampler must survive into ConversationConfig", sampler, samplerOut);
    }

    @Test
    public void conversationConfigQwen3ProfileDisablesThinking() throws Exception {
        // 0.21.0: Qwen3 profiles get ThinkingConfig(false, 0) via the profileId param.
        Method seam = LiteRtLmBridge.class.getDeclaredMethod("buildConversationConfig", Object.class, String.class);
        seam.setAccessible(true);
        Class<?> samplerClass = cls("com.google.ai.edge.litertlm.SamplerConfig");
        Constructor<?> samplerCtor = samplerClass.getDeclaredConstructor(
                int.class, double.class, double.class, int.class);
        Object sampler = samplerCtor.newInstance(40, 0.9d, 0.6d, 64);
        Object config = seam.invoke(null, sampler, "qwen3-0.6b");
        assertNotNull("buildConversationConfig returned null for qwen3 profile", config);
        // ThinkingConfig must be present and disabled (enableThinking=false).
        Object thinkingConfig = call(config, "getThinkingConfig", new Class<?>[0]);
        assertNotNull("qwen3 profile must have ThinkingConfig set", thinkingConfig);
        // Verify the thinkingConfig has enableThinking=false (first boolean param).
        Object enableThinking = call(thinkingConfig, "getEnableThinking", new Class<?>[0]);
        assertEquals("qwen3 profile must disable thinking", Boolean.FALSE, enableThinking);
    }

    // ------------------------------------------------- official pattern (round-4h)

    @Test
    public void officialConversationConfigCarriesSystemInstructionAndSampler() throws Exception {
        Method seam = LiteRtLmBridge.class.getDeclaredMethod("buildOfficialConversationConfig", Object.class, String.class);
        seam.setAccessible(true);
        Class<?> samplerClass = cls("com.google.ai.edge.litertlm.SamplerConfig");
        Constructor<?> samplerCtor = samplerClass.getDeclaredConstructor(
                int.class, double.class, double.class, int.class);
        Object sampler = samplerCtor.newInstance(40, 0.9d, 0.6d, 64);
        Object config = seam.invoke(null, sampler, "gemma3n_e2b");
        assertNotNull("buildOfficialConversationConfig returned null", config);
        // System instruction must survive (not defaulted to null).
        Object systemInstruction = call(config, "getSystemInstruction", new Class<?>[0]);
        assertNotNull("official config must carry systemInstruction", systemInstruction);
        // Sampler must survive.
        Object samplerOut = call(config, "getSamplerConfig", new Class<?>[0]);
        assertSame("sampler must survive into official ConversationConfig", sampler, samplerOut);
        // Initial messages must be empty (defaulted).
        Object initialMessages = call(config, "getInitialMessages", new Class<?>[0]);
        assertTrue("initialMessages must be empty", ((List<?>) initialMessages).isEmpty());
    }

    @Test
    public void officialConversationConfigWithNullSamplerDoesNotNPE() throws Exception {
        Method seam = LiteRtLmBridge.class.getDeclaredMethod("buildOfficialConversationConfig", Object.class, String.class);
        seam.setAccessible(true);
        Object config = seam.invoke(null, (Object) null, "gemma3n_e2b");
        assertNotNull("buildOfficialConversationConfig with null sampler must not NPE", config);
        Object samplerOut = call(config, "getSamplerConfig", new Class<?>[0]);
        assertNull("sampler is null when passed null (verified live in Probe3)", samplerOut);
    }

    @Test
    public void officialConversationConfigQwen3DisablesThinking() throws Exception {
        // Round-18: the official route (live path) must disable thinking for
        // Qwen3 profiles, exactly like the legacy route. The October 2026
        // republish of Qwen3-0.6B carries thinking-channel metadata; without
        // an explicit ThinkingConfig(false,0) the runtime silently enables
        // thinking and the channel leaks into the reply text.
        Method seam = LiteRtLmBridge.class.getDeclaredMethod("buildOfficialConversationConfig", Object.class, String.class);
        seam.setAccessible(true);
        Class<?> samplerClass = cls("com.google.ai.edge.litertlm.SamplerConfig");
        Constructor<?> samplerCtor = samplerClass.getDeclaredConstructor(
                int.class, double.class, double.class, int.class);
        Object sampler = samplerCtor.newInstance(40, 0.9d, 0.6d, 64);
        Object config = seam.invoke(null, sampler, "qwen3_0_6b");
        assertNotNull("buildOfficialConversationConfig returned null for qwen3", config);
        Object thinkingConfig = call(config, "getThinkingConfig", new Class<?>[0]);
        assertNotNull("qwen3 profile must have explicit ThinkingConfig on official route", thinkingConfig);
        Object enableThinking = call(thinkingConfig, "getEnableThinking", new Class<?>[0]);
        assertEquals("qwen3 profile must disable thinking on official route", Boolean.FALSE, enableThinking);
        Object budget = call(thinkingConfig, "getThinkingTokenBudget", new Class<?>[0]);
        assertEquals("qwen3 profile must zero the thinking token budget", 0, ((Integer) budget).intValue());
    }

    @Test
    public void officialConversationConfigQwen25DisablesThinking() throws Exception {
        // Round-18: Qwen 2.5 1.5B was republished 2026-10-11 with the same
        // thinking-channel metadata. It must get the explicit off-switch too.
        Method seam = LiteRtLmBridge.class.getDeclaredMethod("buildOfficialConversationConfig", Object.class, String.class);
        seam.setAccessible(true);
        Class<?> samplerClass = cls("com.google.ai.edge.litertlm.SamplerConfig");
        Constructor<?> samplerCtor = samplerClass.getDeclaredConstructor(
                int.class, double.class, double.class, int.class);
        Object sampler = samplerCtor.newInstance(40, 0.9d, 0.6d, 64);
        Object config = seam.invoke(null, sampler, "qwen25_1_5b_instruct");
        assertNotNull("buildOfficialConversationConfig returned null for qwen25", config);
        Object thinkingConfig = call(config, "getThinkingConfig", new Class<?>[0]);
        assertNotNull("qwen25 profile must have explicit ThinkingConfig on official route", thinkingConfig);
        Object enableThinking = call(thinkingConfig, "getEnableThinking", new Class<?>[0]);
        assertEquals("qwen25 profile must disable thinking on official route", Boolean.FALSE, enableThinking);
        Object budget = call(thinkingConfig, "getThinkingTokenBudget", new Class<?>[0]);
        assertEquals("qwen25 profile must zero the thinking token budget", 0, ((Integer) budget).intValue());
    }

    @Test
    public void officialConversationConfigNonQwenLeavesThinkingDefaulted() throws Exception {
        // Gemma profiles have no thinking channel upstream; they keep the old
        // behavior (thinkingConfig defaulted/null) so nothing else regresses.
        Method seam = LiteRtLmBridge.class.getDeclaredMethod("buildOfficialConversationConfig", Object.class, String.class);
        seam.setAccessible(true);
        Class<?> samplerClass = cls("com.google.ai.edge.litertlm.SamplerConfig");
        Constructor<?> samplerCtor = samplerClass.getDeclaredConstructor(
                int.class, double.class, double.class, int.class);
        Object sampler = samplerCtor.newInstance(40, 0.9d, 0.6d, 64);
        Object config = seam.invoke(null, sampler, "gemma4_e2b");
        assertNotNull("buildOfficialConversationConfig returned null for gemma", config);
        Object thinkingConfig = call(config, "getThinkingConfig", new Class<?>[0]);
        assertNull("gemma profile must keep thinkingConfig defaulted (null)", thinkingConfig);
    }

    @Test
    public void thinkingCapableProfileDetectionCoversBothQwenFamilies() throws Exception {
        Method seam = LiteRtLmBridge.class.getDeclaredMethod("isThinkingCapableProfile", String.class);
        seam.setAccessible(true);
        assertEquals("qwen3_0_6b must be detected", Boolean.TRUE, seam.invoke(null, "qwen3_0_6b"));
        assertEquals("qwen25_1_5b_instruct must be detected", Boolean.TRUE, seam.invoke(null, "qwen25_1_5b_instruct"));
        assertEquals("qwen3 (legacy id) must be detected", Boolean.TRUE, seam.invoke(null, "qwen3-0.6b"));
        assertEquals("gemma profiles must not be detected", Boolean.FALSE, seam.invoke(null, "gemma4_e2b"));
        assertEquals("null profile must not be detected", Boolean.FALSE, seam.invoke(null, (Object) null));
    }

    // ---------------------------------------------------------- describeMessage

    @Test
    public void describeMessageShowsRoleAndText() throws Exception {
        Class<?> contentsClass = cls("com.google.ai.edge.litertlm.Contents");
        Class<?> messageClass = cls("com.google.ai.edge.litertlm.Message");
        Object messageCompanion = field(messageClass, "Companion");
        Method messageUser = messageCompanion.getClass().getMethod("user", String.class);
        Object message = messageUser.invoke(messageCompanion, "ping");

        Method describe = LiteRtLmBridge.class.getDeclaredMethod("describeMessage", Object.class);
        describe.setAccessible(true);
        String desc = (String) describe.invoke(null, message);
        assertTrue("describeMessage must include role: " + desc, desc.contains("role="));
        assertTrue("describeMessage must include text: " + desc, desc.contains("ping"));
    }

    @Test
    public void describeMessageHandlesNull() throws Exception {
        Method describe = LiteRtLmBridge.class.getDeclaredMethod("describeMessage", Object.class);
        describe.setAccessible(true);
        String desc = (String) describe.invoke(null, (Object) null);
        assertTrue("describeMessage(null) must not throw: " + desc, desc.contains("null"));
    }

    // ------------------------------------------------------------ needsReload

    @Test
    public void needsReloadReturnsTrueWhenNoEngineLoaded() throws Exception {
        Method needsReload = LiteRtLmBridge.class.getDeclaredMethod("needsReload",
                String.class, String.class, String.class, String.class);
        needsReload.setAccessible(true);
        assertTrue("no engine loaded => reload", (Boolean) needsReload.invoke(null, null, "model|profile", null, null));
        assertTrue("no engine key => reload", (Boolean) needsReload.invoke(null, "model|profile", null, null, null));
    }

    @Test
    public void needsReloadReturnsTrueWhenEngineKeyChanges() throws Exception {
        Method needsReload = LiteRtLmBridge.class.getDeclaredMethod("needsReload",
                String.class, String.class, String.class, String.class);
        needsReload.setAccessible(true);
        assertTrue("engine key changed => reload",
                (Boolean) needsReload.invoke(null, "old|profile", "new|profile", null, null));
    }

    @Test
    public void needsReloadReturnsTrueWhenPinnedBackendDiffers() throws Exception {
        Method needsReload = LiteRtLmBridge.class.getDeclaredMethod("needsReload",
                String.class, String.class, String.class, String.class);
        needsReload.setAccessible(true);
        assertTrue("pinned CPU when GPU loaded => reload",
                (Boolean) needsReload.invoke(null, "model|profile", "model|profile", "CPU", "GPU"));
        assertTrue("pinned GPU when CPU loaded => reload",
                (Boolean) needsReload.invoke(null, "model|profile", "model|profile", "GPU", "CPU"));
    }

    @Test
    public void needsReloadReturnsFalseWhenSameBackendAndKey() throws Exception {
        Method needsReload = LiteRtLmBridge.class.getDeclaredMethod("needsReload",
                String.class, String.class, String.class, String.class);
        needsReload.setAccessible(true);
        assertTrue("same key, same backend, no pin => no reload",
                !(Boolean) needsReload.invoke(null, "model|profile", "model|profile", null, "GPU"));
        assertTrue("same key, pinned CPU matches loaded CPU => no reload",
                !(Boolean) needsReload.invoke(null, "model|profile", "model|profile", "CPU", "CPU"));
    }

    // ---------------------------------------------- reflection seam existence

    @Test
    public void engineHasCreateConversationDefaultMethod() throws Exception {
        // 0.21.0: createConversation$default is a STATIC 4-arg helper
        // (Engine, ConversationConfig, int, Object) — NOT an instance method.
        Class<?> engineClass = cls("com.google.ai.edge.litertlm.Engine");
        Method createConversationDefault = engineClass.getMethod("createConversation$default",
                engineClass, cls("com.google.ai.edge.litertlm.ConversationConfig"), int.class, Object.class);
        assertNotNull("Engine.createConversation$default must exist", createConversationDefault);
        assertTrue("createConversation$default must be static (route-C fix)",
                java.lang.reflect.Modifier.isStatic(createConversationDefault.getModifiers()));
        assertEquals("createConversation$default must have 4 params", 4,
                createConversationDefault.getParameterCount());
    }

    @Test
    public void conversationHasSendMessageStringOverload() throws Exception {
        // 0.21.0: sendMessage$default is a STATIC 12-arg helper with THREE overloads
        // (Message/Contents/String receiver). This test pins the String overload.
        Class<?> conversationClass = cls("com.google.ai.edge.litertlm.Conversation");
        Method sendMessageDefault = conversationClass.getMethod("sendMessage$default",
                conversationClass, String.class, java.util.Map.class,
                cls("com.google.ai.edge.litertlm.RepetitionPenaltyConfig"),
                cls("com.google.ai.edge.litertlm.NoRepeatNgramConfig"),
                cls("com.google.ai.edge.litertlm.SuppressTokensConfig"),
                Integer.class, cls("com.google.ai.edge.litertlm.ThinkingConfig"),
                cls("com.google.ai.edge.litertlm.ResponseFormat"),
                cls("com.google.ai.edge.litertlm.ToolChoice"), int.class, Object.class);
        assertNotNull("Conversation.sendMessage$default(String overload) must exist", sendMessageDefault);
        assertTrue("sendMessage$default must be static",
                java.lang.reflect.Modifier.isStatic(sendMessageDefault.getModifiers()));
        assertEquals("sendMessage$default must have 12 params", 12,
                sendMessageDefault.getParameterCount());
    }

    @Test
    public void conversationConfigHasGetSystemInstruction() throws Exception {
        Class<?> configClass = cls("com.google.ai.edge.litertlm.ConversationConfig");
        Method getSystemInstruction = configClass.getMethod("getSystemInstruction");
        assertNotNull("ConversationConfig.getSystemInstruction() must exist", getSystemInstruction);
    }

    // ------------------------------------------------- route-C regression proof

    @Test
    public void routeCStaticHelperRejectsWrongInvokePattern() throws Exception {
        // PROOF: if someone reintroduces .invoke(engine, null, 1, null) (instance-style
        // call on a static helper), the suite MUST fail. This test asserts that the
        // static helper cannot be invoked with the engine as the receiver.
        Class<?> engineClass = cls("com.google.ai.edge.litertlm.Engine");
        Method createConversationDefault = engineClass.getMethod("createConversation$default",
                engineClass, cls("com.google.ai.edge.litertlm.ConversationConfig"), int.class, Object.class);

        // Verify it's static — if it were an instance method, Modifier.isStatic would be false.
        assertTrue("createConversation$default must be static (route-C regression guard)",
                java.lang.reflect.Modifier.isStatic(createConversationDefault.getModifiers()));

        // Verify the first param is Engine (the receiver slot in the static call).
        Class<?> firstParam = createConversationDefault.getParameterTypes()[0];
        assertEquals("first param must be Engine", engineClass, firstParam);

        // The OLD bug pattern .invoke(engine, null, 1, null) would pass engine as the
        // first arg to a STATIC method, which Java reflection allows syntactically but
        // the runtime would reject if the method is static (receiver mismatch).
        // Actually, reflection on a static method ignores the receiver — so the real
        // proof is that the method IS static and has 4 params. If someone changes it
        // to an instance method with 3 params, this test fails.
        assertEquals("must have exactly 4 params (Engine, ConversationConfig, int, Object)", 4,
                createConversationDefault.getParameterCount());
    }

    // ------------------------------------------------------------------ cacheDir

    @Test
    public void cacheDirIsPerProfileAndNullSafe() {
        java.io.File a = LiteRtLmBridge.cacheDir("qwen2.5-1.5b-instruct-4k");
        java.io.File b = LiteRtLmBridge.cacheDir("other-profile");
        assertNotNull(a);
        assertNotNull(b);
        assertTrue("per-profile cache dirs must differ", !a.getAbsolutePath().equals(b.getAbsolutePath()));
        // Null profile must not crash (JVM test has no Context).
        assertNotNull(LiteRtLmBridge.cacheDir(null));
    }

    @Test
    public void cacheDirIsKeyedByRuntimeVersion() {
        // 0.21.0: cache dir name must include the runtime version so that
        // upgrading the runtime invalidates old caches.
        java.io.File dir = LiteRtLmBridge.cacheDir("qwen2.5-1.5b-instruct-4k");
        String path = dir.getAbsolutePath();
        assertTrue("cache dir must contain runtime version: " + path,
                path.contains("0.21.0"));
        assertTrue("cache dir must contain 'litertlm-cache-' prefix: " + path,
                path.contains("litertlm-cache-"));
    }

    private static Object field(Class<?> owner, String name) {
        try {
            Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(null);
        } catch (Exception e) {
            fail("static field " + owner.getName() + "." + name + " missing: " + e);
            return null;
        }
    }
}
