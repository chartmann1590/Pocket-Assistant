# Round 6d — Fix 6c's Broken Gate (Test Compile Error)

## DEFECT LIST

**Root cause:** `app/src/test/java/com/charles/pocketassistant/BulkPreviewLocalizationTest.kt` (package `com.charles.pocketassistant`) calls `AssistantViewModel.bulkPreviewCardText` at lines 70, 96, 146, 156, 165 but does not import `AssistantViewModel`. The class lives in package `com.charles.pocketassistant.ui` (see `ui/ViewModels.kt`). Other tests import it correctly; see `BulkTaskApplierTest.kt` line 17.

**Environment:** Sakura's gate run (06:05 EST Dec 24) confirmed Java is available at `/opt/homebrew/opt/openjdk@17`. Round 6c's claim "Java not available" was false; the gate was never executed in 6c.

## PLAN

1. Write this progress file and commit.
2. Add the missing import: `import com.charles.pocketassistant.ui.AssistantViewModel`.
3. If any other unresolved references appear once it compiles, fix them the same minimal way.
4. Run full gate: `./gradlew testDebugUnitTest testDebugBridgeContract lintDebug assembleDebug --offline` with exact documented env (JAVA_HOME=/opt/homebrew/opt/openjdk@17, ANDROID_HOME=/opt/homebrew/share/android-commandlinetools, PATH includes /opt/homebrew/bin).
5. Count tests/failures from XML under `app/build/test-results`, not from console vibes.
6. If gate fails again, read the actual error, fix the root cause minimally, re-run until green or until a failure you cannot fix (report honestly).
7. Verify the English assertion at ~line 96 makes sense: bulkPreviewCardText ignores `reply` and renders summary+lines+confirm; if an assertion is logically inverted and fails, fix it to match documented behavior.
8. Update this file with fix, gate counts from XML, lint result, assembleDebug result, commit hashes, Sakura device steps.
9. ONE push at the end. Then STOP.

## STATUS LOG

[START] Reading round-6c context and brief. Verified Java available at /opt/homebrew/opt/openjdk@17 (openjdk version "17.0.21.1"). Confirmed defect: test file missing import for AssistantViewModel (lives in .ui package).

[1] Next: write this progress file and commit.
