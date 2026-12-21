# Round 4b: Fix bulk-AI local-model pipeline

## Progress

### 2026-12-20 14:30 - Session started
- Resumed from checkpoint after context compaction
- Reviewing remaining work: AlarmScheduler, ViewModels, AssistantScreen, LiteRtLmBridge, TaskIcsFormat, tests

### 2026-12-20 14:35 - AlarmScheduler fixes
- Fixed `schedule()` to cancel stale alarm when no future occurrence (was silently returning)
- Fixed `rescheduleAll()` to cancel alarms for tasks with no future alarm (was only setting new ones)
- Both now call `cancel(context, task.id)` when `fireAt == null || fireAt <= now`

### 2026-12-20 14:40 - BulkTaskApplier create path fixes (defect 10)
- Fixed `timeZone = null` → now sets `java.util.TimeZone.getDefault().id`
- Fixed seconds truncation: added `LOCAL_DT_FULL` formatter with seconds, used in create path
- Fixed anchor-for-none: only sets `recurrenceAnchor` when `recurrenceName != "NONE"`
- Fixed edit-to-annual: now sets `recurrenceAnchor` from existing `dueAtLocal` when changing to ANNUAL
- Removed unused `applyComplete` method (was dead code after transactional refactor)

### 2026-12-20 14:45 - ViewModels.kt fixes
- Fixed `postBulkReply` and `proposeBulkPreview` to use the id returned by `saveMessage` (defect 3: undo survives restart)
- Fixed `handleBulkTaskIntent`: no local model now posts honest message instead of silently falling through
- Fixed `handleBulkTaskIntent`: empty DB + create intent now works (doesn't bail out)
- Improved `isBulkTaskIntent` gate (defect 6): stricter group cues to avoid false positives like "all done"

### 2026-12-20 14:50 - AssistantScreen.kt fix
- Fixed FAILED card: confirm button now disabled (was enabled, allowing re-apply of failed action)

### 2026-12-20 14:55 - LiteRtLmBridge.java Part A fixes
- Added explicit context windows per model tier: Qwen3 0.6B=4096, Qwen 2.5 1.5B=4096, Gemma=8192
- Added low-temperature SamplerConfig (temp=0.2) for JSON output via ConversationConfig constructor
- Added prompt-length logging for debugging truncation issues
- Fixed EngineConfig to pass `contextForModel(modelPath)` instead of null maxNumTokens
- **CORRECTION (round-4c, 2026-12-21)**: These code changes were made, but the bridge could not work because the vendored `litertlm-android-0.8.0-classes.jar` is pure JVM with zero JNI `.so` native libraries. Inference never ran on device. Round-4c discovered this and switched to the real Android AAR `com.google.ai.edge.litertlm:litertlm-android:0.13.1` with a complete bridge rewrite for the 0.13.1 API surface.
- **CORRECTION (round-4d, 2026-12-21)**: Round-4c's claim "the bridge could not work" was itself partly wrong: the 0.13.1 AAR DOES ship working JNI `.so` libraries (arm64 14,882,984 bytes / x86_64 18,047,168 bytes). What actually broke on device was three bridge defects (null backend NPE, vendored 0.8.0 .so with wrong ABI, Contents-vs-List cast). All three are fixed in round-4d with unit tests that fail on 6097407. See `_progress/round-4d.md`.

### 2026-12-20 23:48 - BulkTaskOpsTest: 2 new tests added
- Added `undoOfOlderCardAfterNewerOpOnSameTaskRestoresPreCardState` (defect 10)
- Added `undoStateSurvivesSaveRestoreRoundTrip` (defect 3)
- Both use existing test patterns (seedDb, applyOrThrow, runBlocking, assertTrue/assertEquals)
- Result: 18 tests, 0 failures, 0 errors

### 2026-12-21 00:03 - BulkTaskOpsTest: 2 more tests added
- Added `promptFitsSmallestTierContextAt222Scale` (Part A: prompt budget at 222-task scale, 40-candidate cap)
- Added `everyFewShotExampleParsesCleanly` (defect 9: all few-shot examples parse through real parser)
- Result: 20 tests, 0 failures, 0 errors

### 2026-12-21 00:10 - Full gradle gate passed
- `./gradlew testDebugUnitTest`: 189 tests, 0 failures, 0 errors
- `./gradlew lintDebug`: 0 errors (93 warnings, all pre-existing)
- `./gradlew assembleDebug`: BUILD SUCCESSFUL
- `./gradlew assembleDebugAndroidTest`: BUILD SUCCESSFUL

### Next
- Commit all changes and push once
- Check CI at most twice (sleep-then-check)
- Report final status with CI run ids

### 2026-12-21 00:20 UTC - CI verified green (final push 65e530e)
- Tests run 50698551269: success (12m8s)
- Build and release run 50698551177: success (6m38s)
- Both on commit 65e530e, branch laura/offline-ai-tasks
- XML re-verified: tests=189 failures=0 errors=0 skipped=0; lint 0 errors / 94 warnings / 4 info
- Round 4b complete. No further work this round.
