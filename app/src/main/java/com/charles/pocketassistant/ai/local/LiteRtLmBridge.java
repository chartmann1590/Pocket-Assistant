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
 * Round-4d rewrite fixing the three proven 4c/4b device defects:
 *  (a) EngineConfig has ONE `backend` field (not cpu/gpu/npu slots). The old code
 *      passed null backends + mask 0x1C, which NPE'd inside EngineConfig's init:
 *      "Parameter specified as non-null is null: ... parameter backend". Now the
 *      backend instance is passed in slot 1 (bits 2,3,5 set => 0x2C: vision,
 *      audio default to null; maxNumImages defaults).
 *  (b) The vendored 0.8.0 .so files were deleted; the 0.13.1 AAR ships matching
 *      native libs (arm64 14,882,984 / x86_64 18,047,168 bytes).
 *  (c) Message.getContents() returns a `Contents` wrapper (which holds
 *      List<Content> via its own getContents()), NOT a List. The old code cast
 *      the Contents object straight to List => ClassCastException. extractText
 *      now unwraps Message -> Contents -> List<Content>, and also handles a raw
 *      Contents or String.
 *
 * Backend is an abstract class with nested Backend$GPU / Backend$CPU / Backend$NPU
 * (no static fields), so backends are created via their no-arg constructors.
 * EngineConfig / ConversationConfig use Kotlin marker constructors:
 * constructor(..., int $mask, DefaultConstructorMarker). Bit i SET means
 * parameter i uses its default value, so nulls at set-bit positions are safe.
 * Conversation.sendMessage has a primary 2-arg form (Message, Map) plus a
 * static sendMessage$default(Conversation, Message, Map, int, Object) helper.
 * The context window comes from the selected model profile
 * (LocalModelProfile.contextWindowTokens), never from filename guessing.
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
    private static final String CONTENTS_CLASS = "com.google.ai.edge.litertlm.Contents";
    private static final String CONTENT_TEXT_CLASS = "com.google.ai.edge.litertlm.Content$Text";
    private static final String SAMPLER_CONFIG_CLASS = "com.google.ai.edge.litertlm.SamplerConfig";
    private static final String DEFAULT_CONSTRUCTOR_MARKER_CLASS =
        "kotlin.jvm.internal.DefaultConstructorMarker";

    // EngineConfig primary ctor (0.13.1, verified via javap):
    // (String modelPath, Backend backend, Backend visionBackend, Backend audioBackend,
    //  Integer maxNumTokens, Integer maxNumImages, String cacheDir)
    // then (int $mask, DefaultConstructorMarker). Mask bit i SET => parameter i uses
    // its default. We pass modelPath + backend + maxNumTokens + cacheDir explicitly
    // and let visionBackend (bit 2), audioBackend (bit 3) and maxNumImages (bit 5)
    // default: bits 2,3,5 set => 0b00101100 = 0x2C.
    // NOTE: bit 1 (backend) is CLEAR because we pass the real backend instance —
    // passing null there with bit 1 set NPEs inside EngineConfig's init block.
    private static final int ENGINE_CONFIG_MASK = 0x2C;

    // ConversationConfig primary ctor (0.13.1, verified via javap):
    // (Contents systemInstruction, List<Message> initialMessages,
    //  List<? extends ToolProvider> tools, SamplerConfig samplerConfig,
    //  boolean automaticToolCalling, List<Channel> channels,
    //  Map<String,Object> extraContext, LoraConfig loraConfig)
    // then (int $mask, DefaultConstructorMarker). We pass only the sampler: every
    // other bit set => 0b11110111 = 0xF7 (bit 3 clear so the sampler value is used).
    private static final int CONVERSATION_CONFIG_MASK = 0xF7;

    private final Context appContext;
    private final Object lock = new Object();

    private Object engine;
    private String loadedEngineKey;
    private String loadedBackend;
    private String loadedProfileId;
    private int loadedContextWindow;

    @Inject
    public LiteRtLmBridge(@ApplicationContext Context appContext) {
        this.appContext = appContext.getApplicationContext();
        INSTANCE_FOR_SEAM = this;
    }

    /**
     * Run one prompt against the installed model. [profileId] selects the
     * context window (ModelConfig.profileFor); the engine is reloaded when the
     * profile changes because every profile shares the same file path.
     *
     * Logs the backend, profile tier, context window and prompt length on every
     * call so device diagnostics can convict the exact layer.
     */
    @NonNull
    public String generate(@NonNull String modelPath, @NonNull String prompt, @Nullable String profileId)
            throws Exception {
        synchronized (lock) {
            long startedAt = System.currentTimeMillis();
            int contextWindow = contextForProfile(profileId);
            Log.i(TAG, "generate() profile=" + profileId + " contextWindow=" + contextWindow
                + " promptLength=" + prompt.length());
            ensureEngineLocked(modelPath, profileId);
            Object conversation = null;
            try {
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
                Log.i(TAG, "Generated response backend=" + loadedBackend + " profile=" + loadedProfileId
                    + " contextWindow=" + loadedContextWindow + " promptLength=" + prompt.length()
                    + " chars=" + output.length() + " elapsedMs=" + (System.currentTimeMillis() - startedAt));
                return output;
            } finally {
                closeQuietly(conversation);
            }
        }
    }

    /**
     * Like [generate] but pins the engine to ONE backend (used by the self-test
     * CPU auto-probe). [backendName] must be "GPU" or "CPU"; any other value
     * falls back to the default GPU-then-CPU order.
     */
    @NonNull
    public String generate(@NonNull String modelPath, @NonNull String prompt, @Nullable String profileId,
            @Nullable String backendName) throws Exception {
        synchronized (lock) {
            long startedAt = System.currentTimeMillis();
            int contextWindow = contextForProfile(profileId);
            Log.i(TAG, "generate(backend=" + backendName + ") profile=" + profileId
                + " contextWindow=" + contextWindow + " promptLength=" + prompt.length());
            ensureEngineLocked(modelPath, profileId, backendName);
            Object conversation = null;
            try {
                Object samplerConfig = createLowTemperatureSampler();
                Object conversationConfig = buildConversationConfig(samplerConfig);
                conversation = engine.getClass()
                    .getMethod("createConversation", Class.forName(CONVERSATION_CONFIG_CLASS))
                    .invoke(engine, conversationConfig);
                Object message = buildUserMessage(prompt);
                Class<?> conversationClass = Class.forName("com.google.ai.edge.litertlm.Conversation");
                Method sendMessageDefault = conversationClass.getMethod(
                    "sendMessage$default",
                    conversationClass, Class.forName(MESSAGE_CLASS), java.util.Map.class, int.class, Object.class
                );
                Object messageOutput = sendMessageDefault.invoke(null, conversation, message, null, 2, null);
                String output = extractText(messageOutput);
                Log.i(TAG, "Generated response backend=" + loadedBackend + " profile=" + loadedProfileId
                    + " contextWindow=" + loadedContextWindow + " promptLength=" + prompt.length()
                    + " chars=" + output.length() + " elapsedMs=" + (System.currentTimeMillis() - startedAt));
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

    /**
     * Extracts text from a sendMessage() result.
     *
     * 0.13.1 shape (verified via javap): Message.getContents() returns a
     * `Contents` object (NOT a List) which holds List<Content> behind its own
     * getContents(). Content$Text extends Content and carries getText().
     * Also accepts a raw Contents or a plain String for robustness.
     *
     * Static seam for contract tests.
     */
    @NonNull
    static String extractText(@Nullable Object message) throws Exception {
        if (message == null) {
            return "";
        }
        // Case 1: plain String (defensive — sendMessage returns Message, but be safe).
        if (message instanceof String) {
            return ((String) message).trim();
        }
        // Case 2: Message -> getContents() -> Contents -> getContents() -> List<Content>.
        Object contents = null;
        Class<?> messageClass = Class.forName(MESSAGE_CLASS);
        if (messageClass.isInstance(message)) {
            contents = messageClass.getMethod("getContents").invoke(message);
        } else if (Class.forName(CONTENTS_CLASS).isInstance(message)) {
            // Case 3: raw Contents.
            contents = message;
        } else {
            throw new IllegalStateException(
                "Unexpected sendMessage result type: " + message.getClass().getName());
        }
        if (contents == null) {
            return "";
        }
        @SuppressWarnings("unchecked")
        List<Object> values = (List<Object>) Class.forName(CONTENTS_CLASS)
            .getMethod("getContents").invoke(contents);
        if (values == null) {
            return "";
        }
        Class<?> textClass = Class.forName(CONTENT_TEXT_CLASS);
        StringBuilder builder = new StringBuilder();
        Method getTextMethod = textClass.getMethod("getText");
        for (Object value : values) {
            if (!textClass.isInstance(value)) {
                // Non-text parts (image, audio, tool call) are skipped — the local
                // text model only ever produces Content$Text.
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
        ensureEngineLocked(modelPath, profileId, null);
    }

    /**
     * [pinnedBackend] ("GPU"/"CPU") forces a single backend for the self-test
     * CPU probe; null keeps the default GPU-then-CPU fallback order.
     */
    private void ensureEngineLocked(@NonNull String modelPath, @Nullable String profileId,
            @Nullable String pinnedBackend) throws Exception {
        String engineKey = modelPath + "|" + (profileId == null ? "" : profileId);
        if (engine != null && engineKey.equals(loadedEngineKey) && isInitialized(engine)) {
            return;
        }
        closeLocked();

        String[] backendOrder = ("GPU".equals(pinnedBackend) || "CPU".equals(pinnedBackend))
            ? new String[] { pinnedBackend }
            : new String[] { "GPU", "CPU" };
        Exception lastError = null;
        for (String backendName : backendOrder) {
            try {
                Object backend = newBackend(backendName);
                Object config = buildEngineConfig(modelPath, backend, contextForProfile(profileId),
                    cacheDir(profileId).getAbsolutePath());
                Class<?> engineClass = Class.forName(ENGINE_CLASS);
                Object candidate = engineClass.getConstructor(Class.forName(ENGINE_CONFIG_CLASS))
                    .newInstance(config);
                engineClass.getMethod("initialize").invoke(candidate);
                engine = candidate;
                loadedEngineKey = engineKey;
                loadedBackend = backendName;
                loadedProfileId = profileId;
                loadedContextWindow = contextForProfile(profileId);
                Log.i(TAG, "Initialized LiteRT-LM backend=" + loadedBackend + " profile=" + profileId
                    + " contextWindow=" + loadedContextWindow + " for " + modelPath);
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
     * (String modelPath, Backend backend, Backend visionBackend, Backend audioBackend,
     *  Integer maxNumTokens, Integer maxNumImages, String cacheDir, int $mask,
     *  DefaultConstructorMarker).
     *
     * The backend instance goes in slot 1 (bit 1 CLEAR — see ENGINE_CONFIG_MASK
     * above); vision/audio default via bits 2,3; maxNumImages defaults via bit 5.
     *
     * Static seam for contract tests (no instance state needed).
     */
    @Nullable
    static Object buildEngineConfig(@NonNull String modelPath, @NonNull Object backend,
            int contextWindowTokens, @Nullable String cacheDirPath) throws Exception {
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
            backend, // slot 1: the real backend (GPU or CPU) — NOT null (defect (a) fix)
            null, // visionBackend defaults (bit 2 set)
            null, // audioBackend defaults (bit 3 set)
            contextWindowTokens,
            null, // maxNumImages defaults (bit 5 set)
            cacheDirPath,
            ENGINE_CONFIG_MASK,
            null
        );
    }

    /**
     * Builds ConversationConfig through the 0.13.1 marker constructor with only
     * the sampler supplied. Static seam for contract tests.
     */
    @Nullable
    static Object buildConversationConfig(@Nullable Object samplerConfig) throws Exception {
        Class<?> conversationConfigClass = Class.forName(CONVERSATION_CONFIG_CLASS);
        Class<?> markerClass = Class.forName(DEFAULT_CONSTRUCTOR_MARKER_CLASS);
        Constructor<?> ctor = conversationConfigClass.getConstructor(
            Class.forName(CONTENTS_CLASS),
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
            null, // initialMessages defaults (bit 1 set)
            null, // tools defaults (bit 2 set)
            samplerConfig,
            false, // automaticToolCalling (bit 4 set => default; value ignored, pass false)
            null, // channels defaults (bit 5 set)
            null, // extraContext defaults (bit 6 set)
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
        loadedProfileId = null;
        loadedContextWindow = 0;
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

    /**
     * Per-profile cache directory (round-4d defect fix: the old shared
     * "litertlm-cache" dir meant profile switches reused a stale cache).
     * Keyed by profile id; falls back to "default" for a null profile.
     *
     * Static, null-Context-safe seam for contract tests: when appContext is null
     * (JVM test), returns a temp-backed dir under java.io.tmpdir.
     */
    @NonNull
    static File cacheDir(@Nullable String profileId) {
        String key = (profileId == null || profileId.isBlank()) ? "default" : profileId;
        File base;
        if (INSTANCE_FOR_SEAM == null || INSTANCE_FOR_SEAM.appContext == null) {
            base = new File(System.getProperty("java.io.tmpdir", "/tmp"));
        } else {
            base = INSTANCE_FOR_SEAM.appContext.getNoBackupFilesDir();
        }
        File dir = new File(base, "litertlm-cache-" + key);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    /** Test seam holder: null in JVM tests (no Hilt), real instance on device. */
    @Nullable
    private static LiteRtLmBridge INSTANCE_FOR_SEAM;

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