package com.charles.pocketassistant.ai.local;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.List;

import javax.inject.Inject;
import javax.inject.Singleton;

import dagger.hilt.android.qualifiers.ApplicationContext;

/**
 * Reflection bridge to LiteRT-LM (com.google.ai.edge.litertlm).
 *
 * Round-4c rewrite for the real 0.13.1 Android AAR:
 *  - Backend is an abstract class with nested Backend$GPU / Backend$CPU / Backend$NPU
 *    (no static fields), so backends are created via their no-arg constructors.
 *  - EngineConfig / ConversationConfig use Kotlin marker constructors:
 *    constructor(..., int $mask, DefaultConstructorMarker). Bit i SET means
 *    parameter i uses its default value, so nulls at set-bit positions are safe.
 *  - Conversation.sendMessage has a primary 2-arg form (Message, Map) plus a
 *    static sendMessage$default(Conversation, Message, Map, int, Object) helper.
 *  - The context window comes from the selected model profile
 *    (LocalModelProfile.contextWindowTokens), never from filename guessing.
 *
 * The app couples to this library purely through reflection, so no compile-time
 * dependency exists here; the unit tests exercise the same reflection paths
 * against the real 0.13.1 classes on the test classpath.
 */
@Singleton
public final class LiteRtLmBridge implements AutoCloseable {
    private static final String TAG = "LiteRtLmBridge";

    private static final String ENGINE_CLASS = "com.google.ai.edge.litertlm.Engine";
    private static final String ENGINE_CONFIG_CLASS = "com.google.ai.edge.litertlm.EngineConfig";
    private static final String BACKEND_CLASS = "com.google.ai.edge.litertlm.Backend";
    private static final String BACKEND_GPU_CLASS = "com.google.ai.edge.litertlm.Backend$GPU";
    private static final String BACKEND_CPU_CLASS = "com.google.ai.edge.litertlm.Backend$CPU";
    private static final String CONVERSATION_CONFIG_CLASS = "com.google.ai.edge.litertlm.ConversationConfig";
    private static final String MESSAGE_CLASS = "com.google.ai.edge.litertlm.Message";
    private static final String MESSAGE_COMPANION_CLASS = "com.google.ai.edge.litertlm.Message$Companion";
    private static final String CONTENT_TEXT_CLASS = "com.google.ai.edge.litertlm.Content$Text";
    private static final String SAMPLER_CONFIG_CLASS = "com.google.ai.edge.litertlm.SamplerConfig";
    private static final String DEFAULT_CONSTRUCTOR_MARKER_CLASS =
        "kotlin.jvm.internal.DefaultConstructorMarker";

    // EngineConfig primary ctor: (String modelPath, Backend cpuBackend, Backend gpuBackend,
    // Backend npuBackend, Integer maxNumTokens, Integer maxNumImages, String cacheDir)
    // then (int $mask, DefaultConstructorMarker). Mask bits set = parameter uses default.
    // We pass modelPath + cacheDir explicitly and let the three backend slots + maxNumImages
    // default: bits 2,3,4,5 set => 0b011100 = 0x1C.
    private static final int ENGINE_CONFIG_MASK = 0x1C;

    // ConversationConfig primary ctor: (Contents systemInstruction, List<Message> contents,
    // List<Tool> tools, SamplerConfig sampler, boolean automaticToolCalling,
    // List<ToolDeclaration> toolDeclarations, Map<String,String> environment, LoraConfig lora)
    // then (int $mask, DefaultConstructorMarker). We pass only the sampler: every other
    // bit set => 0b11110111 = 0xF7 (bit 3 clear so the sampler value is used).
    private static final int CONVERSATION_CONFIG_MASK = 0xF7;

    private final Context appContext;
    private final Object lock = new Object();

    private Object engine;
    private String loadedEngineKey;
    private String loadedBackend;

    @Inject
    public LiteRtLmBridge(@ApplicationContext Context appContext) {
        this.appContext = appContext.getApplicationContext();
    }

    /**
     * Run one prompt against the installed model. [profileId] selects the
     * context window (ModelConfig.profileFor); the engine is reloaded when the
     * profile changes because every profile shares the same file path.
     */
    @NonNull
    public String generate(@NonNull String modelPath, @NonNull String prompt, @Nullable String profileId)
            throws Exception {
        synchronized (lock) {
            ensureEngineLocked(modelPath, profileId);
            Object conversation = null;
            try {
                Log.i(TAG, "Prompt length: " + prompt.length() + " chars");
                Object samplerConfig = createLowTemperatureSampler();
                Object conversationConfig = buildConversationConfig(samplerConfig);
                conversation = engine.getClass()
                    .getMethod("createConversation", Class.forName(CONVERSATION_CONFIG_CLASS))
                    .invoke(engine, conversationConfig);
                Object message = buildUserMessage(prompt);
                // sendMessage$default(conversation, message, null, 2, null):
                // mask bit 1 set => options Map parameter uses its default.
                Class<?> conversationClass = Class.forName("com.google.ai.edge.litertlm.Conversation");
                Method sendMessageDefault = conversationClass.getMethod(
                    "sendMessage$default",
                    conversationClass, Class.forName(MESSAGE_CLASS), java.util.Map.class, int.class, Object.class
                );
                Object messageOutput = sendMessageDefault.invoke(null, conversation, message, null, 2, null);
                String output = extractText(messageOutput);
                Log.i(TAG, "Generated response with backend=" + loadedBackend + ", chars=" + output.length());
                return output;
            } finally {
                closeQuietly(conversation);
            }
        }
    }

    /** Keep a 2-arg overload for existing callers (defaults to the default profile). */
    @NonNull
    public String generate(@NonNull String modelPath, @NonNull String prompt) throws Exception {
        return generate(modelPath, prompt, ModelConfig.INSTANCE.getDefaultProfile().getId());
    }

    @NonNull
    public String currentBackend() {
        synchronized (lock) {
            return loadedBackend == null ? "" : loadedBackend;
        }
    }

    @Override
    public void close() {
        synchronized (lock) {
            closeLocked();
        }
    }

    @NonNull
    private String extractText(@NonNull Object message) throws Exception {
        Class<?> textClass = Class.forName(CONTENT_TEXT_CLASS);
        @SuppressWarnings("unchecked")
        List<Object> values = (List<Object>) Class.forName(MESSAGE_CLASS).getMethod("getContents").invoke(message);

        StringBuilder builder = new StringBuilder();
        Method getTextMethod = textClass.getMethod("getText");
        for (Object value : values) {
            if (!textClass.isInstance(value)) {
                continue;
            }
            String text = (String) getTextMethod.invoke(value);
            if (text == null || text.isBlank()) {
                continue;
            }
            if (builder.length() > 0) {
                builder.append('\n');
            }
            builder.append(text);
        }
        return builder.toString().trim();
    }

    /**
     * Context window for the selected profile, via ModelConfig (single source of
     * truth). Replaces the old dead contextForModel() filename matching: every
     * profile installs to the same filename, so paths cannot distinguish them.
     */
    static int contextForProfile(@Nullable String profileId) {
        return ModelConfig.INSTANCE.profileFor(profileId).getContextWindowTokens();
    }

    private void ensureEngineLocked(@NonNull String modelPath, @Nullable String profileId) throws Exception {
        String engineKey = modelPath + "|" + (profileId == null ? "" : profileId);
        if (engine != null && engineKey.equals(loadedEngineKey) && isInitialized(engine)) {
            return;
        }
        closeLocked();

        Exception lastError = null;
        for (String backendName : new String[] { "GPU", "CPU" }) {
            try {
                Object backend = newBackend(backendName);
                Object config = buildEngineConfig(modelPath, backend, contextForProfile(profileId));
                Class<?> engineClass = Class.forName(ENGINE_CLASS);
                Object candidate = engineClass.getConstructor(Class.forName(ENGINE_CONFIG_CLASS))
                    .newInstance(config);
                engineClass.getMethod("initialize").invoke(candidate);
                engine = candidate;
                loadedEngineKey = engineKey;
                loadedBackend = backendName;
                Log.i(TAG, "Initialized LiteRT-LM backend=" + loadedBackend + " for " + modelPath
                    + " profile=" + profileId);
                return;
            } catch (Exception error) {
                lastError = unwrap(error);
                Log.w(TAG, "LiteRT-LM backend failed: " + backendName, lastError);
            }
        }
        if (lastError != null) {
            throw lastError;
        }
        throw new IllegalStateException("Unable to initialize LiteRT-LM.");
    }

    /** Backend$GPU / Backend$CPU are abstract-class nested types with no-arg ctors. */
    @NonNull
    private Object newBackend(@NonNull String backendName) throws Exception {
        String className = "GPU".equals(backendName) ? BACKEND_GPU_CLASS : BACKEND_CPU_CLASS;
        Class<?> backendClass = Class.forName(className);
        return backendClass.getConstructor().newInstance();
    }

    /**
     * Builds EngineConfig through the 0.13.1 marker constructor:
     * (String, Backend, Backend, Backend, Integer, Integer, String, int, DefaultConstructorMarker).
     * Package-private seam for contract tests.
     */
    @Nullable
    Object buildEngineConfig(@NonNull String modelPath, @NonNull Object backend, int contextWindowTokens)
            throws Exception {
        Class<?> engineConfigClass = Class.forName(ENGINE_CONFIG_CLASS);
        Class<?> markerClass = Class.forName(DEFAULT_CONSTRUCTOR_MARKER_CLASS);
        Constructor<?> ctor = engineConfigClass.getConstructor(
            String.class,
            Class.forName(BACKEND_CLASS),
            Class.forName(BACKEND_CLASS),
            Class.forName(BACKEND_CLASS),
            Integer.class,
            Integer.class,
            String.class,
            int.class,
            markerClass
        );
        return ctor.newInstance(
            modelPath,
            null, // cpuBackend defaults (bit 2 set)
            null, // gpuBackend defaults (bit 3 set)
            null, // npuBackend defaults (bit 4 set)
            contextWindowTokens,
            null, // maxNumImages defaults (bit 5 set)
            cacheDir().getAbsolutePath(),
            ENGINE_CONFIG_MASK,
            null
        );
    }

    /**
     * Builds ConversationConfig through the 0.13.1 marker constructor with only
     * the sampler supplied. Package-private seam for contract tests.
     */
    @Nullable
    Object buildConversationConfig(@Nullable Object samplerConfig) throws Exception {
        Class<?> conversationConfigClass = Class.forName(CONVERSATION_CONFIG_CLASS);
        Class<?> markerClass = Class.forName(DEFAULT_CONSTRUCTOR_MARKER_CLASS);
        Constructor<?> ctor = conversationConfigClass.getConstructor(
            Class.forName("com.google.ai.edge.litertlm.Contents"),
            List.class,
            List.class,
            Class.forName(SAMPLER_CONFIG_CLASS),
            boolean.class,
            List.class,
            java.util.Map.class,
            Class.forName("com.google.ai.edge.litertlm.LoraConfig"),
            int.class,
            markerClass
        );
        return ctor.newInstance(
            null, // systemInstruction defaults (bit 0 set)
            null, // contents defaults (bit 1 set)
            null, // tools defaults (bit 2 set)
            samplerConfig,
            false, // automaticToolCalling (bit 4 set => default; value ignored, pass false)
            null, // toolDeclarations defaults (bit 5 set)
            null, // environment defaults (bit 6 set)
            null, // lora defaults (bit 7 set)
            CONVERSATION_CONFIG_MASK,
            null
        );
    }

    /** Message.Companion.user(String) — the 0.13.1 way to build a user turn. */
    @NonNull
    private Object buildUserMessage(@NonNull String prompt) throws Exception {
        Object companion = Class.forName(MESSAGE_CLASS).getField("Companion").get(null);
        return Class.forName(MESSAGE_COMPANION_CLASS)
            .getMethod("user", String.class)
            .invoke(companion, prompt);
    }

    private boolean isInitialized(@NonNull Object candidate) throws Exception {
        Object value = candidate.getClass().getMethod("isInitialized").invoke(candidate);
        return value instanceof Boolean && (Boolean) value;
    }

    /**
     * Low-temperature sampler for structured JSON output.
     * SamplerConfig(int topK, double topP, double temperature, int seed) is unchanged in 0.13.1.
     */
    @Nullable
    private Object createLowTemperatureSampler() {
        try {
            Class<?> samplerConfigClass = Class.forName(SAMPLER_CONFIG_CLASS);
            Constructor<?> constructor = samplerConfigClass.getConstructor(
                int.class, double.class, double.class, int.class
            );
            // topK=40, topP=0.9, temperature=0.2, seed=42 (deterministic)
            return constructor.newInstance(40, 0.9, 0.2, 42);
        } catch (Exception e) {
            Log.w(TAG, "Could not create SamplerConfig; falling back to defaults", e);
            return null;
        }
    }

    private void closeLocked() {
        closeQuietly(engine);
        engine = null;
        loadedEngineKey = null;
        loadedBackend = null;
    }

    private void closeQuietly(Object target) {
        if (target == null) {
            return;
        }
        try {
            target.getClass().getMethod("close").invoke(target);
        } catch (Exception ignored) {
            // Ignore shutdown errors from the runtime.
        }
    }

    @NonNull
    private File cacheDir() {
        File dir = new File(appContext.getNoBackupFilesDir(), "litertlm-cache");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    @NonNull
    private Exception unwrap(@NonNull Exception error) {
        Throwable cause = error;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        if (cause instanceof Exception) {
            return (Exception) cause;
        }
        return error;
    }
}