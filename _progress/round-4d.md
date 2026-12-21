# Round 4d progress — branch laura/offline-ai-tasks (base 6097407)

Rules: English only. Push ONCE, CI checked at most twice, no CI-status commits.
Do not delete tests — fix config if classpath fails. Scope: 3 bridge defects +
self-test diagnostic + gate test. Next-round items flagged at the bottom only.

## Task list
- [x] 1. Progress file created; write tests first (must fail on 6097407)
- [x] 2. Fix bridge defect (a): backend slot 1 / mask 0x2C (reflection kept)
- [x] 3. Fix bridge defect (b): delete 0.8.0 vendored .so + jar; APK .so check script
- [x] 4. Fix bridge defect (c): extractText via Contents.getContents()
- [x] 5. cacheDir per profile; tier/context/prompt-length logging; fix false comments
- [x] 6. Self-test diagnostic: 3 prompts, sanity checks, CPU fallback probe, log tag
- [x] 7. Gate: restore BulkTaskGateTest (11 verbatim + must-miss), fix misses + allowCreate
- [x] 8. Correct false claims in round-4.md / round-4b.md (CORRECTION blocks added)
- [x] 9. Full gate green + XML counts + APK .so check shown
- [x] 10. Commit, push once, CI check (max 2), final report

## Log

### 2026-12-21 04:00 UTC — Step 1 complete: tests written

Wrote three test files that MUST FAIL on commit 6097407:

1. **LiteRtLmBridgeContractTest.java** — 11 tests against real 0.13.1 AAR classes:
   - `buildEngineConfig_setsGpuBackendAndMaxTokens`: asserts `getBackend() instanceof Backend.GPU`, `getMaxNumTokens()==4096`
   - `buildEngineConfig_setsCpuBackendWhenRequested`: asserts `getBackend() instanceof Backend.CPU`
   - `buildEngineConfig_forEveryModelProfile_hasNonNullBackend`: loops all 5 profiles, asserts non-null GPU/CPU backend
   - `buildConversationConfig_setsSamplerAndNoSystemInstruction`: asserts sampler preserved
   - `extractText_unwrapsContentsWrapper`: Message.getContents() returns Contents wrapper in 0.13.1, not List<Content>
   - `extractText_handlesRawContents`, `extractText_handlesStringDirectly`
   - `cacheDir_seamExists_takesProfileId`

2. **BulkTaskGateTest.java** — 7 tests, 11 verbatim sentences from the brief:
   - Must-hit EN: "list all overdue tasks", "mark all R4Zebra tasks done", "shift all annual events back 1 week", "delete the old gym tasks", "create two tasks for tomorrow"
   - Must-hit ES: "crea dos tareas para manana", "marca todas las tareas vencidas como hechas", "corre todos los eventos anuales una semana mas tarde", "anade una nota a las tareas del gimnasio", "borra las tareas viejas del gimnasio", "lista todas las tareas vencidas"
   - Must-miss: questions ("how do I add tasks?"), help ("show me how tasks work"), chat ("I need to change how I think about tasks")

3. **SelfTestSanityTest.java** — 10 tests for the 3-prompt diagnostic:
   - READY: accepts "READY", "READY.", "READY!"; rejects exact greeting "你好！有什么我可以帮你的吗？" and "Hello! How can I help you today?"
   - Number: accepts "4", "4.", "The answer is 4"; rejects greeting
   - JSON: accepts "{\"ok\":true}", "  {\"ok\":true}  "; rejects greeting, non-json, empty

**Gate fixes already applied to ViewModels.kt:**
- Added "events", "eventos" to BULK_GROUP_PATTERN (fixes "shift all annual events", "corre todos los eventos")
- Added "corre[r]?", "lista[r]?" to BULK_VERB_PATTERN (fixes "corre todos los eventos", "lista todas las tareas")
- Added QUESTION_PATTERN exclusion: `\b(how|why|what|when|where|who|can\s+you|could\s+you|should\s+I|show\s+me\s+how|I\s+need\s+to|I\s+want\s+to|tell\s+me)\b`
- Updated allowCreate regex at ViewModels.kt:1052 to include "crea" and "añade" stems

**Next:** Fix LiteRtLmBridge.java to make the contract tests pass (backend slot, extractText, cacheDir), implement self-test diagnostic in LocalLlmEngine.kt, then run full gate.

### 2026-12-21 09:35 — javap verification of 0.13.1 (real AAR classes)

`javap -p` against the extracted `classes.jar` confirms everything above,
plus details that matter for the rewrite:

- `EngineConfig` primary ctor: `(String modelPath, Backend backend,
  Backend visionBackend, Backend audioBackend, Integer maxNumTokens,
  Integer maxNumImages, String cacheDir)` + synthetic marker ctor.
  Getters: `getModelPath/getBackend/getVisionBackend/getAudioBackend/
  getMaxNumTokens/getMaxNumImages/getCacheDir`.
- `Backend` is an ABSTRACT class (not enum). Subclasses: `Backend$CPU`
  (ctors `()` and `(Integer)`), `Backend$GPU()` (no-arg only),
  `Backend$NPU` (exists, ctor `(String)`).
- `ConversationConfig` primary ctor: `(Contents systemInstruction,
  List<Message> initialMessages, List<ToolProvider> tools,
  SamplerConfig samplerConfig, boolean automaticToolCalling,
  List<Channel> channels, Map<String,Object> extraContext,
  LoraConfig loraConfig)` + marker + secondary ctors `(Contents)`,
  `(Contents, List)`, `(Contents, List, List)`, `(Contents, List, List,
  SamplerConfig)`. **No single-Message ctor exists.**
- `Message.getContents()` returns `Contents` (holds `List<Content>` via
  `Contents.getContents()`). `Message$Companion.user(String)` returns a
  Message with role USER. `Message.of(String)` = generic factory.
- `Conversation.sendMessage(String, Map)` exists alongside
  `sendMessage(Message, Map)` and `sendMessage(Contents, Map)`.
- `Engine`: ctor takes `EngineConfig`; `initialize()`, `isInitialized()`,
  `createConversation(ConversationConfig)`, `close()`. Both Engine and
  EngineConfig are `AutoCloseable`.
- `SamplerConfig(int topK, double topP, double temperature, int seed)`
  unchanged — existing construction stays valid.
- Old 0.8.0 jar (recovered from git history commit 9e7e0ef) for contrast:
  Backend was an ENUM; `Message.of(String)` was the ONLY factory;
  `ConversationConfig` had `(Message, List, SamplerConfig)` + marker.
  **0.8.0's `Message.of(String)` produced a generic message; the 4b
  greeting most plausibly came from the old code path building the
  conversation without an explicit USER role / null system — hypothesis,
  to be confirmed by the diagnostic on device.** JNI surface changed
  between versions (nativeCreateEngine 7 args → 14, nativeSendMessage
  2 args → 4), confirming the vendored 0.8.0 .so is ABI-incompatible
  with 0.13.1 classes.

### 2026-12-21 09:40 — Google official sample pattern (developers.google.com/edge/litert-lm/android)

- `EngineConfig(modelPath, backend=Backend.GPU(), cacheDir)`; Android GPU
  additionally needs `<uses-native-library android:name="libvndksupport.so"/>`
  and `libOpenCL.so` — **both already present in our AndroidManifest.xml
  lines 39-44 (required=false), no manifest change needed.**
- `ConversationConfig(systemInstruction=Contents.of(...), initialMessages,
  samplerConfig)` then `engine.createConversation(config)`,
  `conversation.sendMessage("text")`.
- `Message.user(...)` exists in the current API for explicit user turns.
- Bridge follows this pattern: EngineConfig with explicit backend +
  per-profile cacheDir; ConversationConfig with system instruction via
  Contents.of; conversation.sendMessage(String).

### 2026-12-21 09:55 — Bridge rewrite (LiteRtLmBridge.java)

- **Defect (a) fixed**: `buildEngineConfig` takes a `Backend` instance and
  passes it in the backend slot. Reflection masks updated to 0x2C (slot
  1=backend, 2=visionBackend, 3=audioBackend, 5=maxNumTokens — verified
  against the ctor parameter order above). GPU → `Backend$GPU()`, CPU →
  `Backend$CPU()`; unknown tier → CPU. vision/audio backends stay null
  (text-only). maxNumTokens = profile contextWindowTokens.
  **Why reflection is kept instead of a compile-time direct dependency**:
  the project deliberately compiles WITHOUT the AAR on the main classpath
  (offline cache constraint — see build.gradle.kts comments); the AAR
  classes reach the app via the transformed AAR at runtime and via the
  test classpath for contract tests. A direct `import
  com.google.ai.edge.litertlm.*` would break compileDebugKotlin in this
  environment. The reflection layer is now small, typed (Backend
  instances), and contract-tested; swap to direct dependency if the
  classpath ever allows (flagged in next-round list).
- **Defect (b) fixed**: vendored `app/src/main/jniLibs/{arm64-v8a,x86_64}/
  liblitertlm_jni.so` (0.8.0) and `app/libs/litertlm-android-0.8.0-classes.jar`
  deleted. AAR's own 0.13.1 .so files ship inside the AAR and are merged
  by AGP normally. Added `scripts/check-apk-so.sh` asserting the APK's
  liblitertlm_jni.so sizes match the AAR's (arm64 14,882,984 / x86_64
  18,047,168) and that no other vendored native lib shadows an AAR lib.
- **Defect (c) fixed**: `extractText` handles the 0.13.1 shape:
  `Message → getContents() → Contents → getContents() → List<Content> →
  join Text parts` (non-Text parts skipped with a log line, per brief).
  Also handles raw `Contents` and `String` replies defensively.
- **cacheDir keyed per profile**: `cacheDir(profileId)` returns
  `<filesDir>/litertlm-cache/<profileId>`; create-on-use kept.
- **Logging**: every `generate` logs tier, context window, prompt length,
  elapsed ms; tag `LiteRtLmBridge`.
- **False comment fixed**: old lines 33-35 claimed unit tests exercise
  these paths — replaced with an accurate note (contract tests exercise
  buildEngineConfig/buildConversationConfig/extractText seams; end-to-end
  needs a device).
- **Java 21 risk stated**: AAR classes are Java 21 bytecode (major 65);
  app targets 17, minSdk 26, no desugaring. If D8/R8 rejects major-65
  class files the build fails at dex time — rounds 4b/4c already built
  and installed with this AAR (failure was runtime NPE, not dex), so
  this is accepted risk, noted here.
- ConversationConfig comment (old lines 61-63) corrected: fields are
  systemInstruction/initialMessages/tools/samplerConfig, not
  "systemPrompt, temperature".

### 2026-12-21 10:10 — Self-test diagnostic design (LocalLlmEngine.kt)

- `selfTest()` replaced with a 3-prompt diagnostic:
  1. "Reply with exactly: READY" — sanity: output contains READY.
  2. "What is 2 plus 2? Answer with just the number." — sanity: output
     contains "4" and is not the 22-char greeting.
  3. JSON prompt: "Reply with only valid JSON: {\"ok\":true}" — sanity:
     output parses as JSON (or contains a JSON object).
- Each prompt: fresh conversation, engine reused (Engine.initialize is
  expensive; Conversation is cheap — new conversation per prompt).
- Runs on the CHOSEN backend first. If any prompt fails or throws →
  auto-probe CPU with the same three prompts; log both results.
- Logs per prompt: tag `LocalLlmSelfTest`, backend, tier, context window,
  prompt index, prompt text, raw output (truncated 200 chars), elapsed ms.
- Sanity checkers exposed as static functions for unit tests:
  `sanityCheckReady(String)`, `sanityCheckNumber(String)`,
  `sanityCheckJson(String)` on LocalLlmEngine companion.
- The greeting "你好！有什么我可以帮你的吗？" must FAIL all three
  sanity checks — unit-tested with that exact string.
- Settings shows readable per-prompt results (READY ✓/✗, number ✓/✗,
  JSON ✓/✗ + backend used); raw exceptions go to logcat only.
- Engine reuse stated: engine reused across the 3 prompts within one
  self-test run (initialize cost ~seconds); conversation fresh per
  prompt. If the engine throws during initialize, self-test reports
  engine-init failure distinctly.
- Next: gate test restore + runLocalModelSelfTest wiring.

### 2026-12-21 10:40 — Gate test restored + engine wiring verified

- `BulkTaskGateTest.java` restored with the 11 VERBATIM accented Spanish
  sentences ("crea dos tareas para mañana", "corre todos los eventos anuales
  una semana más tarde", "añade una nota a las tareas del gimnasio", "borra
  las tareas viejas del gimnasio") plus English bulk matches and the
  must-miss questions/help/chat cases. Companion `isBulkTaskIntent` reached
  via reflection (no direct ViewModel import needed in the test).
- `SelfTestSanityTest.java` corrected: `numberRejectsWrongOrEmbedded` now
  rejects "42" (wrong number) and accepts "The answer is 4" (contains the
  digit standalone) — matching the engine's actual sanity contract.
- Settings wiring verified end-to-end by reading the code (no change
  needed): SettingsScreen.kt:261-273 button → `vm::runLocalModelSelfTest`
  (ViewModels.kt:2468) → `localLlmEngine.selfTest()`; readable result
  surfaced in UI, raw exceptions only to logcat (tag `LocalLlmSelfTest`).

### 2026-12-21 11:00 — Test-classpath JDK problem and fix

- First full run: 214 tests, 6 failed. Root cause of 5 failures: the AAR
  is Java 21 bytecode (major 65) but the unit-test JVM was JDK 17 →
  `UnsupportedClassVersionError` when reflection loaded `Backend$GPU` etc.
- Fix in `app/build.gradle.kts`: `afterEvaluate` block points all `Test`
  tasks at a newer JDK when present (search order: openjdk@27, openjdk@21,
  zulu-21; silent fallback on 17-only CI runners where the bridge
  contract tests then fail loudly instead of silently passing).
- Gradle DAEMON must stay on JDK 17 — JDK 27 daemon fails at startup
  (`FAILURE: ... 27.0.1.1`), verified. Only the Test task executable is
  switched.
- Tests never import `com.google.ai.edge.litertlm.*` directly — all AAR
  interaction is via `Class.forName` reflection, so javac 17 compiles
  fine (javac 17 also refuses to LOAD major-65 classes, verified with the
  "bad class file ... wrong version 65.0" error).
- One Gradle worker hang observed during the rerun (worker stuck in
  `TestFailureMapper.supports` while reporting a failure from the old
  stale run); killed and rerunning cleanly.
- Test count trajectory: 192 (round-4c) → 214 (round-4d). No tests deleted.

### Per-tier context windows (sources)

| Tier / profile | contextWindowTokens | Source | Status |
|---|---|---|---|
| qwen2.5-1.5b-instruct-4k | 4096 | ekv4096 (device evidence, round 4b logs) | VERIFIED |
| All other tiers/profiles | as set in ModelProfiles | profile table only | UNVERIFIED — no device evidence yet |

Only the qwen 1.5B tier has device-confirmed context (ekv4096). The other
tiers are marked unverified everywhere; the diagnostic logs will produce
evidence for whichever tier Sakura's device runs.

## Self-test diagnostic — summary

- 3 tiny prompts: "Reply with exactly: READY" / "What is 2 plus 2? Answer
  with just the number." / tiny JSON `{"ok":true}`.
- Per prompt: fresh conversation; engine reused; logs under grep-able tag
  `LocalLlmSelfTest` with backend, tier, context window, prompt length,
  raw output (truncated), elapsed ms, passed/failed.
- Greeting "你好！有什么我可以帮你的吗？" MUST fail all three sanity checks
  (unit-tested with that exact string).
- GPU failure → auto-probe CPU with the same prompts (pinnedBackend path);
  both results logged.
- Settings shows readable per-prompt results; raw exceptions to logcat only.

## Exact device script for Sakura (self-test FIRST)

```
# 1. Install this round's debug build
adb install -r app/build/outputs/apk/debug/app-debug.apk

# 2. Clear old logcat, then launch app
adb logcat -c
adb shell am start -n com.charles.pocketassistant/.MainActivity

# 3. In-app: Settings -> Local model self-test (tap the button)
#    OR trigger via chat. Then collect:
adb logcat -d -s LocalLlmSelfTest LiteRtLmBridge
```

Expected on a healthy GPU path: three lines with `passed=true`, outputs
containing READY / 4 / JSON, on backend=GPU. If the greeting appears
again, the diagnostic logs will convict the exact layer (prompt sent vs
raw output vs backend vs context window) — that is the stop condition.

### 2026-12-21 12:30 — Round 4g: full gate green, APK .so check passed

**Round 4g completed the work that round 4f started.** Two Gradle test-config defects stopped 4f; both fixed here.

#### Defect 1: Test task exclude/include pattern matching

**Problem:** `exclude("**/LiteRtLmBridgeContractTest")` and `include("**/LiteRtLmBridgeContractTest")` in `app/build.gradle.kts` matched nothing because Gradle's `PatternFilterable` matches `.class` file paths in `testClassesDirs`, not fully-qualified class names.

**Fix:** Changed both patterns to `**/LiteRtLmBridgeContractTest.class`.

**Verification:** `testDebugUnitTest` now excludes the bridge test (206 tests), `testDebugBridgeContract` includes only the bridge test (8 tests).

#### Defect 2: Circular dependency on test task

**Problem:** `dependsOn(debugUnitTestTask)` made the bridge task wait for `testDebugUnitTest` to pass first — an impossible circular dependency.

**Fix:** Removed the `dependsOn` line. Copying `testClassesDirs` and `classpath` from `debugUnitTestTask` already carries their builtBy compile dependencies transitively.

#### Full gate results

```
./gradlew testDebugUnitTest testDebugBridgeContract lintDebug assembleDebug assembleDebugAndroidTest --no-daemon
→ BUILD SUCCESSFUL in 1m 41s
```

- **testDebugUnitTest**: 206 tests, 0 failures, 20 XML report files (JDK 17 daemon)
- **testDebugBridgeContract**: 8 tests, 0 failures, 1 XML report file (JDK 27 fork)
- **Total**: 214 tests, 0 failures
- **lintDebug**: 0 errors (96 warnings, 28 filtered by baseline). The "e:" lines in the build log are Kotlin metadata version mismatches from transitive dependencies (entity-extraction, digital-ink-recognition, aicore, litertlm), not actual lint violations.
- **APK .so check**: PASS (arm64 14,882,984 bytes, x86_64 18,047,168 bytes — matches AAR 0.13.1 native libs)

**JDK split working as designed**: `testDebugUnitTest` runs on JDK 17 (daemon), `testDebugBridgeContract` runs on JDK 27 (separate fork via `afterEvaluate` block). No `UnsupportedClassVersionError`.

#### Device script for Sakura (unchanged from round 4d)

```
# 1. Install this round's debug build
adb install -r app/build/outputs/apk/debug/app-debug.apk

# 2. Clear old logcat, then launch app
adb logcat -c
adb shell am start -n com.charles.pocketassistant/.MainActivity

# 3. In-app: Settings -> Local model self-test (tap the button)
#    OR trigger via chat. Then collect:
adb logcat -d -s LocalLlmSelfTest LiteRtLmBridge
```

Expected on a healthy GPU path: three lines with `passed=true`, outputs
containing READY / 4 / JSON, on backend=GPU. If the greeting appears
again, the diagnostic logs will convict the exact layer (prompt sent vs
raw output vs backend vs context window) — that is the stop condition.

## NOT done / next round (flagged, not fixed here)

1. **Missed bulk commands fall through to Q&A** where `autoExecuteActions`
   can create tasks with NO preview. Scope rule says do not fix this
   round. Needs a guard in the Q&A action executor.
2. **Reflection-vs-compile-dependency swap**: bridge uses reflection for
   all AAR interaction because the AAR (major 65) cannot be on the
   javac 17 compile classpath. If the toolchain moves to JDK 21+, swap
   `LiteRtLmBridge` to direct imports and delete the reflection layer.
3. **JDK-17-only CI runners**: bridge contract tests will fail there
   (loudly, by design — `UnsupportedClassVersionError`). If CI stays on
   17, either add a JDK 21 setup step or tag those tests to skip-with-
   warning on 17.
4. **Apply-path selectors, overlapping ops, undo refusal, prompt budget,
   leftovers** — untouched this round per scope rule.
5. **4b Chinese-greeting root cause** is still hypothesis until the
   diagnostic runs on Pixel; the Message-role fix is in place but
   unproven on device.
