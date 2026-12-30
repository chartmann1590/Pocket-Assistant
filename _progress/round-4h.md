# Pocket Assistant Round 4h - Diagnostic Matrix

## Task: Model ignores every prompt (Chinese greeting for all prompts)

**Date:** 2026-12-21  
**Branch:** laura/offline-ai-tasks (head 1d2153e)  
**Evidence:** Sakura's device - 15-char Chinese greeting for all three prompts

## PROVEN DEFECTS

### DEFECT 1: CPU probe never ran on CPU
- Logcat shows `generate(backend=CPU)` → `Generated response backend=GPU` (3x)
- No re-initialization, summary lies about backend used
- `ensureEngineLocked` cache key: `modelPath + "|" + profileId` (doesn't evict on backend change)

### DEFECT 2: Backend reporting is dishonest
- Every summary line reports the REQUESTED backend, not `currentBackend()`
- Fix: all log lines must call `currentBackend()` to report what actually ran

## RESEARCH PHASE — COMPLETED (see Research Findings below)

### Questions answered with sources:
1. Official API pattern: systemInstruction in ConversationConfig, not Message. (ai.google.dev)
2. 0.13.1 masks verified correct via javap. 0.18.1 masks DIFFER — upgrade deferred.
3. Chat template lives in .litertlm metadata; 0.18-era model on 0.13.1 runtime = mismatch risk.
4. 0.18.x exists on Maven; offline cache has only 0.13.1. Upgrade = follow-up.

## DIAGNOSTIC MATRIX

### Route A: Official Sample Pattern, GPU
- ConversationConfig with systemInstruction = "You are a helpful assistant."
- conversation.sendMessage(String) with plain String
- Match Google's LiteRT-LM Android guide exactly

### Route B: Official Pattern, Real CPU (after Defect 1 fix)
- Fresh init proving backend switch
- Same official pattern as A, but on CPU

### Route C: Fully Default, GPU then CPU if needed
- engine.createConversation() with NO config
- sendMessage(String)
- Isolates sampler config and mask computation

### Route D: Current Route (comparison only, skip if A/B/C convict)
- No system, Message.user, sendMessage$default

## FIXES REQUIRED

### Fix 1: CPU eviction logic
- Change `ensureEngineLocked` to evict when pinned backend differs from loadedBackend
- Add contract test for eviction decision (pure function if engine can't run on JVM)

### Fix 2: Honest backend reporting
- Every summary line must report `currentBackend()`, not requested backend

### Fix 3: Self-test matrix
- Single tap probes routes A-C
- Log: route name, actual backend, raw output, elapsed time
- Tag: LocalLlmSelfTest
- First passing route becomes THE generate() route

### Fix 4: App generate() on official pattern
- Whichever route passes becomes the app's route
- If CPU works, prefer CPU over GPU
- Log speed numbers in progress file

## BYTECODE VERIFICATION (required)

Before writing reflection for any new call:
- `javap -p` on real 0.13.1 AAR classes
- Verify masks in progress file:
  - Engine.createConversation overloads
  - Conversation.sendMessage overloads and $default helpers
  - Contents.of
  - Message role getters

## READ-BACK REQUIREMENT

Where Message object exists, log:
- extractText(message) + role BEFORE sending
- "The prompt was in the object we sent" evidence

## DONE CRITERIA

- [ ] CPU pin really evicts GPU (tested decision logic)
- [ ] Summaries never lie about backend
- [ ] Self-test matrix A-C (D optional) with per-route logs
- [ ] App generate() on official pattern
- [ ] Contract tests extended for new reflection
- [ ] Full gate passes (unit tests, lint, assemble, APK checks)
- [ ] _progress/round-4h.md complete with:
  - Research answers with sources
  - Bytecode verifications
  - Route-by-route device script
  - Next-round leftovers carried from round-4d.md

## CONSTRAINTS

- English only, text-only, no images
- No CI-status commits
- Push ONCE, check CI at most twice
- Never `gh run watch`
- Do not delete tests
- AdMob stays
- NO merge/master/Play/Console/email to Laura
- Small commits
- Stop when done

## NEXT-ROUND LEFTOVERS (from round-4d.md)

1. **Missed bulk commands fall through to Q&A** where `autoExecuteActions` can create tasks with NO preview. Needs a guard in the Q&A action executor.
2. **Reflection-vs-compile-dependency swap**: bridge uses reflection for all AAR interaction because the AAR (major 65) cannot be on the javac 17 compile classpath. If the toolchain moves to JDK 21+, swap `LiteRtLmBridge` to direct imports and delete the reflection layer.
3. **JDK-17-only CI runners**: bridge contract tests will fail there (loudly, by design — `UnsupportedClassVersionError`). If CI stays on 17, either add a JDK 21 setup step or tag those tests to skip-with-warning on 17.
4. **Apply-path selectors, overlapping ops, undo refusal, prompt budget, leftovers** — untouched this round per scope rule.
5. **4b Chinese-greeting root cause** is still hypothesis until the diagnostic runs on Pixel; the Message-role fix is in place but unproven on device.

## RESEARCH FINDINGS (completed 2026-12-21)

### Q1: Official LiteRT-LM Android API pattern
Source: https://ai.google.dev/edge/litert-lm/android (fetched 2026-12-21)
```kotlin
val engine = Engine(EngineConfig(
    modelPath = "/path/to/model.litertlm",
    backend = Backend.GPU(),
    cacheDir = context.cacheDir.path + "/litert-lm"))
engine.initialize()
val conversation = engine.createConversation(ConversationConfig(
    systemInstruction = Contents.of("You are a helpful assistant."),
    samplerConfig = SamplerConfig(temperature = 0.7, topK = 40)))
val response = conversation.sendMessage("What is the capital of France?")
```
Key points:
- System instruction goes in ConversationConfig.systemInstruction (Contents.of(...)), NOT as a Message.
- Backend chosen at EngineConfig time (GPU() or CPU()), not per-conversation.
- Engine must be initialized before createConversation.
- sendMessage(String) is the simple overload.

### Q2: Reflection masks vs 0.13.1 bytecode — VERIFIED CORRECT
Source: javap -p on extracted 0.13.1 AAR classes.jar (Google Maven).

**EngineConfig** (0.13.1): 7 params + synthetic.
Params: modelPath(String), backend(Backend), visionBackend(Backend), audioBackend(Backend),
maxNumTokens(Integer), maxNumImages(Integer), cacheDir(String).
ENGINE_CONFIG_MASK=0x2C = 0b0101100 → bits 2,3,5 defaulted (visionBackend, audioBackend,
maxNumImages). Bits 0,1,4,6 provided (modelPath, backend, maxNumTokens, cacheDir). CORRECT.

**ConversationConfig** (0.13.1): 8 params + synthetic.
Params: systemInstruction, initialMessages, tools, samplerConfig, automaticToolCalling,
channels, extraContext, prefillPrefaceOnInit.
CONVERSATION_CONFIG_MASK=0xF7 = 0b11110111 → bit 3 clear (samplerConfig provided),
all others defaulted INCLUDING systemInstruction (bit 0). CORRECT for our call, but
systemInstruction IS null — the official pattern passes it. Candidate defect.

**Message.Companion.user(String)**, **Contents.Companion.of(String)**: exist, signatures match.
**Backend.GPU()/Backend.CPU()**: no-arg constructors exist. **Backend.getDisplayName()**: exists.
**Conversation.sendMessage(String)**: exists. sendMessage$default mask=2 (generateConfig
defaulted). CORRECT.

**Engine.createConversation overloads** (0.13.1):
- createConversation() — no-arg, no config
- createConversation(ConversationConfig)
- createConversation(ConversationConfig, int, DefaultConstructorMarker) — synthetic

### Q3: Version mismatch — CONFIRMED RISK
Source: HuggingFace model card (google/gemma-3n-E2B-it-litert-preview, multi-prefill-seq_q8_ekv4096):
"Requires LiteRT-LM v0.18.0 or later." (fetched 2026-12-21)
Source: https://maven.google.com/group-index.xml — litertlm-android published versions:
0.13.0, 0.13.1, 0.14.0, 0.15.0, 0.16.0, 0.17.0, 0.18.0, 0.18.1, 0.19.0, 0.19.1, 0.20.0, 0.21.0.

The installed model file `Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm`
(per ModelConfig.kt) was built for the 0.18+ era. Project pins litertlm-android:0.13.1.
A 0.13.1 runtime loading a 0.18-era model may mis-parse the chat template → identical
canned output regardless of input. LEADING HYPOTHESIS.

Caveat: the "requires 0.18.0" quote is from the gemma-3n card, not necessarily the Qwen2.5
card. The Qwen2.5 file may use a different toolchain. The diagnostic matrix will prove
which layer fails.

### Q4: 0.18.1 upgrade feasibility — DEFERRED
Source: javap -p on 0.18.1 AAR (Google Maven).
**EngineConfig** (0.18.1): 8 params — adds `activationDataType(ActivationDataType)`.
Synthetic ctor: (String, Backend, Backend, Backend, Integer, Integer, String,
ActivationDataType, int, DefaultConstructorMarker). Our 0x2C mask is WRONG for this.
**ConversationConfig** (0.18.1): 11+ params — adds thinkingConfig, enableResponseFormat,
maxOutputToken, loraConfig, prefillPrefaceOnInit. Our 0xF7 mask is WRONG too.
Upgrade would require: re-derive masks, verify native .so in offline cache, re-verify all
contract tests. NOT done this round. Documented as follow-up.

### Q5: Known runtime issue with empty message list
Source: HuggingFace model card (gemma-3n multi-prefill): "Known runtime issue: template
fails with empty message list in certain prefill scenarios. A system message or initial
user message avoids it."
Our code passes no systemInstruction and no initialMessages — conversation starts empty.
This matches the known-issue pattern. Route A (with systemInstruction) will test this.

## ROOT-CAUSE HYPOTHESIS (ranked)
1. **Runtime/model version mismatch** (0.13.1 runtime + 0.18-era model) → template
   mis-parsed → canned greeting.
2. **Empty conversation / no system instruction** → known template issue → degenerate output.
3. **GPU prefill bug** → Route A (GPU) vs Route B (CPU) separates this.
4. **Sampling config** → unlikely to produce identical output for different inputs.

The matrix routes A-D isolate each cause. Whichever route produces DIFFERENT answers per
prompt identifies the working layer; the failing routes pinpoint the defect.

## DEVICE SCRIPT (for Sakura, after APK install)
1. Open Pocket Assistant → Settings → Local AI → tap "Run Self-Test".
2. Grab logcat: `adb logcat -s LocalLlmSelfTest`
3. Expected: 3-4 route lines, each with route name, actual backend, raw output, elapsed ms.
4. If all routes show identical output → runtime/model mismatch confirmed → upgrade AAR.
5. If Route B (CPU) differs from Route A (GPU) → GPU prefill bug.
6. If Route C (no config) works but A/D don't → config/mask issue.
7. Screenshot the logcat lines and send to Charles.
- 17:40Z round-4h: resuming; re-verifying 0.13.1 bytecode before writing reflection
- 17:42Z backed up bridge+engine (.bak-20261221b); re-verified sendMessage$default(String,Map,int,Object), createConversation overloads, ConversationConfig.getSystemInstruction, Message.getRole->Role

## ROUND 4H — COMPLETION STATUS (2026-12-21 18:55 UTC)

All implementation work complete and pushed on branch `laura/offline-ai-tasks`:

- Commits: ef1aabf (bridge fixes), c6f0ec4 (self-test matrix A-D), 8a1b6f9 (contract tests), d399886 (docs). Pushed 1d2153e..d399886.
- Bug fixed during final gate: `buildOfficialConversationConfig` looked up `Contents.of(String)` on the Contents class; it lives on `Contents$Companion` — fixed to `contentsCompanion.getClass().getMethod(...)`.
- Full gate PASSED locally: testDebugUnitTest, testDebugBridgeContract (19/19), lintDebug (0 new errors; 1 error + 28 warnings filtered by pre-existing baseline), assembleDebug, assembleDebugAndroidTest, scripts/check-apk-so.sh PASS (litertlm 0.13.1 native libs, correct sizes).
- CI: both "Build and release" and "Tests" workflows completed success on push d399886.

### Device verification still pending (Sakura)
Run the device script in this file: install debug APK + run GemmaLocalModelEngineTest instrumented test, observe self-test matrix output under tag `LocalLlmSelfTest`, confirm "Local model OK" appears with differentiated answers per prompt.
