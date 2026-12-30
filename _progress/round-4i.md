# Round 4i — LiteRT-LM runtime upgrade (0.13.1 -> 0.21.0 target)

Branch: laura/offline-ai-tasks (base cac110d). Started 2026-12-21.
Rules: no merge, no Play/Console/email, AdMob stays, English only, one push, CI max twice.

## Step log
- 2026-12-21: Repo verified clean at cac110d except 4 untracked .bak-20261221* (never commit). Progress file created.
- 2026-12-21: Google Maven metadata confirmed: <latest>0.21.0</latest>; AARs for 0.21.0 and 0.20.1 both HTTP 200.
- 2026-12-21: Model card minimums verified:
  * Qwen2.5-1.5B-Instruct (our exact file): "This file needs LiteRT-LM 0.18.0 or newer" — HF card litert-community/Qwen2.5-1.5B-Instruct.
  * Qwen3-0.6B.litertlm: "needs litert-lm 0.18.0 or newer"; legacy mixed_int4 removed because pre-0.18 template dropped the user turn on 0.18.0+ — same symptom class as our route A.
  * Gemma-4 E2B: NO explicit "needs X.Y" line on the current card (checked HEAD and the Dec-14 commit ee5aff3). Dec-14 commit (ee5aff3, "Update the .litertlm file ... improve quality, usability and portability") changed externalized weights, chat template, GPU quality fix, metadata supports_thinking/supports_function_calling=true, streaming audio encoder pref_activation_type=fp32_fp16, weight dedup. No stated runtime floor in the commit message either.
  * Gemma-4 E4B: no explicit minimum line on card either.
  * LiteRT-LM v0.20.0 release notes (2026-11-23): no Gemma-4 minimum stated; v0.20.2 (2026-12-09) fixed Apple Silicon Metal for Gemma 4; v0.21.0 (2026-12-17) "removed non-model context size limits for Gemma 4, improved output quality".
  * Conclusion: the "Gemma 4 needs 0.20.0" claim is NOT documented on the cards; user report could not be confirmed from HF. We target 0.21.0 anyway (>= 0.20.0 satisfies the bar; Qwen2.5/Qwen3 floor is 0.18.0; Gemma-4 files were rebuilt Dec 14 and 0.21.0 is the release that explicitly improved Gemma 4 support). If 0.21.0 bytecode blocks something, fallback is 0.20.1 (>= 0.20.0) with the exact blocker documented.
- 2026-12-21: DEPENDENCY SURGERY: `app/build.gradle.kts` bumped to `com.google.ai.edge.litertlm:litertlm-android:0.21.0`; 0.13.1-era exclusions kept (0.21.0 POM still pulls kotlin-reflect 2.4.0 — metadata above kapt 1.9.24's 2.1.0 cap — and kotlinx-coroutines-android 1.11.0 not covered by the cached bom). No other dependency changes; no Kotlin bump attempted (no error to document because nothing was touched).
- 2026-12-21: REAL AAR BYTECODE DERIVATION (javap on the actual 0.21.0 AAR classes.jar, downloaded to `.litertlm-0.21.0/`, untracked):
  * Class file version of the AAR = **major 69 (Java 25)**. FORCED WIRING CHANGE: JVM consumers of the bridge classes (contract-test fork) now require a >= 25 JDK; the old "tolerates class files <= 65" wiring is stale. Machine has JDK 17 + 27; wiring picks 27. CI JDK 21 runners will fail the contract test — leftover 3 restated below.
  * EngineConfig mask-ctor now 11 args: (String modelPath, Backend, Backend vision, Backend audio, Integer maxNumTokens, Integer maxNumImages, String cacheDir, ActivationDataType, SpeculativeDecodingConfig, int mask, DefaultConstructorMarker). Mask bits: 1 modelPath, 2 backend, 4 vision, 8 audio, 16 maxNumTokens, 32 maxNumImages, 64 cacheDir, 128 activationDataType, 256 speculativeDecodingConfig.
  * ENGINE_CONFIG_MASK for (modelPath, backend, maxNumTokens, cacheDir) = bits 2|8|16|64 = **0x1AC** (derived from ctor bytecode, not copied).
  * ConversationConfig mask-ctor now **17 args**: (Contents, List, List, SamplerConfig, boolean automaticToolCalling, List channels, Map extraContext, LoraConfig, boolean prefillPrefaceOnInit, Integer maxOutputToken, ThinkingConfig, boolean enableResponseFormat, Boolean enableSpeculativeDecoding, String chatTemplate, SpeculativeDecodingConfig, int, marker). Mask bits 1..16384 by slot.
  * Defaults read from the ctor bytecode: systemInstruction=null, initialMessages=emptyList, tools=emptyList, samplerConfig=null, automaticToolCalling=**true**, channels=null, extraContext=emptyMap, lora=null, **prefillPrefaceOnInit=FALSE (iconst_0 on bit-256 default path; 10-arg public ctor also passes false)** — verified explicitly, maxOutputToken=null, thinkingConfig=null, enableResponseFormat=false, enableSpeculativeDecoding=null, chatTemplate=null, speculativeDecodingConfig=null.
  * CONVERSATION_CONFIG_MASK legacy (sampler only + explicit thinkingConfig) = **0x7BF6**; OFFICIAL_CONVERSATION_CONFIG_MASK (systemInstruction + sampler, thinkingConfig defaulted) = **0x7FF6** (both re-derived from the 17-slot bit layout).
  * Backend$GPU() and Backend$CPU() no-arg ctors EXIST unchanged; SamplerConfig(int,double,double,int) unchanged; Engine ctor/initialize/isInitialized/close unchanged.
  * Engine.createConversation(ConversationConfig) exists; static `createConversation$default(Engine, ConversationConfig, int, Object)` is **4-arg** (verified via javap: descriptor (Lcom/google/ai/edge/litertlm/Engine;Lcom/google/ai/edge/litertlm/ConversationConfig;ILjava/lang/Object;)Lcom/google/ai/edge/litertlm/Conversation;). Route-C fix: `.invoke(null, engine, null, 1, null)`.
  * Conversation.sendMessage: THREE primary overloads (Message/Contents/String first param), each a 9-arg body; static helpers `sendMessage$default(Conversation, T, Map, RepetitionPenaltyConfig, NoRepeatNgramConfig, SuppressTokensConfig, Integer, ThinkingConfig, ResponseFormat, ToolChoice, int, Object)` = **12 args**. Message-only send mask = **0x1FE** (bits 1-8). Conversation has close() + isAlive() (NO isInitialized()).
  * Message getters unchanged: getRole() -> Role enum (SYSTEM/USER/MODEL/TOOL), getContents() -> Contents. Message$Companion.user(String)/user(Contents)/system/model/of exist. Contents$Companion.of(String)/of(List) exist; Content$Text(String).getText() exists. buildUserMessage/describeMessage/extractText surfaces unchanged.
  * **Qwen3 enable_thinking is cleanly reachable**: `ConversationConfig$ThinkingConfig(boolean enableThinking, int thinkingTokenBudget)` (plus no-arg and (boolean) ctors) is a first-class ConversationConfig slot (bit 1024). No extraContext hack needed — the bridge will pass ThinkingConfig(false, 0) for Qwen3 profiles.
  * No version API in the AAR (no BuildConfig/getVersion class): the single runtime-version constant lives in the bridge.
  * jni libs in 0.21.0: ONE `liblitertlm_jni.so` per ABI (arm64-v8a 10,005,600 B; x86_64 11,172,000 B). No separate GPU-sampler .so ships anymore; check-apk-so.sh gets re-derived from the real built APK.
- 2026-12-21: LiteRtLmBridge.java fully updated for 0.21.0: RUNTIME_VERSION="0.21.0" constant logged at init and in self-test summary; cacheDir keyed by runtime version (filesDir/litertlm-cache-0.21.0); ENGINE_CONFIG_MASK=0x1AC with real Backend object (GPU/CPU) never null; buildConversationConfig(samplerConfig, profileId) 2-arg with ThinkingConfig(false,0) for qwen3 profiles; official config keeps systemInstruction; ALL FOUR sendMessage sites migrated to the 12-arg static helpers with mask 0x1FE; route C fixed to `.invoke(null, engine, null, 1, null)` (static 4-arg createConversation$default, receiver-first).
- 2026-12-21: LocalLlmEngine.kt updated: RouteResult carries actualBackend captured from bridge.currentBackend() after each route (honest, not hardcoded); SelfTestResult gains errorDetail (exception class + message); summarizeRoutes prints actual backend per route, exception details on failure, and "runtime 0.21.0" in the summary.
- 2026-12-21: LiteRtLmBridgeContractTest.java updated for 0.21.0: mask 0x1AC engine-config tests; 2-arg buildConversationConfig; new conversationConfigQwen3ProfileDisablesThinking test; createConversation$default asserted STATIC with 4 params; sendMessage$default String overload asserted 12-param + static; NEW regression test routeCStaticHelperRejectsWrongInvokePattern proves the suite FAILS if the old `.invoke(engine, null, 1, null)` pattern is reintroduced (it asserts the exact descriptor shape); NEW cacheDirIsKeyedByRuntimeVersion unit test.
- 2026-12-21: ModelConfig.kt updated: LocalModelProfile gains minRuntimeVersion (default "0.18.0" = documented Qwen floor; Gemma cards state no floor) + runtimeMeetsMinimum() comparator.
- 2026-12-21: app/build.gradle.kts split-JDK wiring updated: candidates now openjdk@25/@26/@27 + zulu-25/temurin-25 + JAVA_HOME_25_X64 + daemon; threshold >=25; GradleException message names 0.21.0/major 69/JDK 25; lifecycle log renamed round-4i.
- 2026-12-21: .github/workflows/tests.yml updated: unit-tests job installs JDK 25 + 17 (25 first, 17 last = daemon default); step names updated; bridge contract step renamed "JDK 25". Instrumentation job untouched (JDK 17, no AAR classes loaded there).
- 2026-12-21: scripts/check-apk-so.sh updated for 0.21.0 .so sizes (arm64 10,005,600; x86_64 11,172,000 — derived from the extracted 0.21.0 AAR jni/ dir, will re-verify against the real built APK after assembleDebug).


## 2026-12-21 (cont) — Commits made, push pending
- c0e4988: toolchain (AGP 8.13.2, wrapper 8.14.5)
- 5646c37: CI workflow + check-apk-so.sh for 0.21.0
- f7b1d06: bridge + engine + config + contract tests for 0.21.0
- .bak-20261221* and .litertlm-0.21.0/ stay untracked per policy

## CI RESULTS (f7b1d06) — 2026-12-22T00:52Z
- unit-tests: SUCCESS (00:40:58 → 00:44:43)
- build-and-release: SUCCESS (00:40:58 → 00:46:40)
- instrumentation-tests (33): SUCCESS (00:44:50 → 00:52:14)
- deploy-pages: SKIPPED (expected)
- All checks green. CI checked twice per policy. Done.
