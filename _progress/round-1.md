# Round 1 — Baseline + task-model migration

Date: 2026-12-17. Branch: laura/offline-ai-tasks (from master 7886114). Agent: Qwen (text-only).
Brief: docs/BRIEF-laura.md. Tester: Sakura (Pixel 8 Pro).

## PART 1 — Baseline (master-as-branched, toolchain untouched)

Toolchain as found: Gradle wrapper 8.5, AGP 8.3.2, Kotlin 1.9.24, compileSdk 36.
Cached Gradle dists on this mini: 8.9, 8.11.1, 8.14.5. Cached AGP (to verify): 8.5.2 / 8.7.3 / 8.13.2.

### Attempt 1: ./gradlew testDebugUnitTest lintDebug assembleDebug as-is

**Result: BUILD SUCCESSFUL** (3m 36s)

**Test results (from XML):**
- ModelConfigTest: 11 tests, 0 failures
- AiJsonParserTest: 5 tests, 0 failures
- AiRouterTest: 6 tests, 0 failures
- OllamaUrlNormalizerTest: 6 tests, 0 failures
- AssistantDateTimeParserTest: 10 tests, 0 failures
- UpdateDeciderTest: 9 tests, 0 failures
- **Total: 47 tests, 0 failures, 0 errors**

**Lint results:**
- 69 total issues (0 errors, 67 warnings, 2 informational)

**APK:**
- app/build/outputs/apk/debug/app-debug.apk: 302,342,372 bytes (288 MB)

**Warnings in build log:**
- Multiple "incompatible Kotlin metadata version" errors from entity-extraction-16.0.0-beta6, digital-ink-recognition-19.0.0, aicore-0.0.1-exp02, and kotlin-stdlib-2.1.0.
- These are classpath warnings only; they did not prevent compilation or the build.
- The project compiled with Kotlin 1.9.24 while some dependencies were compiled with Kotlin 2.1.0+.
- The flag `-Xskip-metadata-version-check` in app/build.gradle.kts suppresses the hard failure.

**Conclusion:**
The baseline builds green. No toolchain fix needed for round 1. The metadata warnings are noise but not blockers.

---

## PART 2 — Task model migration (to be done)