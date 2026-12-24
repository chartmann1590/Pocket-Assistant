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

[1] Wrote this progress file and committed (efe44a1).

[2] Fixed test file: added missing import `com.charles.pocketassistant.ui.AssistantViewModel` to BulkPreviewLocalizationTest.kt. Committed (da559b2).

[3] Ran full gate with exact documented environment:
- JAVA_HOME=/opt/homebrew/opt/openjdk@17
- ANDROID_HOME=/opt/homebrew/share/android-commandlinetools
- PATH includes /opt/homebrew/bin and $JAVA_HOME/bin
- Command: ./gradlew testDebugUnitTest testDebugBridgeContract lintDebug assembleDebug --offline
- Result: **BUILD SUCCESSFUL** (19s, 69 tasks: 12 executed, 57 up-to-date)

**Gate counts from XML (not console):**

Unit tests (app/build/test-results/testDebugUnitTest/):
- Tests: 371
- Failures: 0
- Errors: 0
- Skipped: 0

Bridge contract tests (app/build/test-results/testDebugBridgeContract/):
- Tests: 22
- Failures: 0
- Errors: 0
- Skipped: 0

**Total: 393 tests, 0 failures**

**Lint result:**
- Lint passed (lintDebug task completed)
- Report: app/build/reports/lint-results-debug.html
- 129 warnings, 2 hints found (14 warnings and 1 hint filtered by baseline)
- No new errors introduced

**assembleDebug result:**
- APK built: app/build/outputs/apk/debug/app-debug.apk (312M)
- Timestamp: Dec 24 06:04

[4] Verified English assertion at line ~96 (BulkPreviewLocalizationTest.kt, `english card is unchanged` test):
- bulkPreviewCardText ignores the `reply` parameter entirely (documented in ViewModels.kt line 876-880: "Round-4r: the model's reply is dropped from the card entirely")
- Test asserts `assertFalse("Must not contain reply text", card.contains("Marking 3"))` — this is correct: the card must NOT contain the reply text
- Assertion is logically sound and passes

[5] Commits made this round:
- efe44a1: Round 6d progress file
- da559b2: Add missing AssistantViewModel import to BulkPreviewLocalizationTest

[6] Sakura device test steps (after gate passes):
1. Set device locale to Spanish (es)
2. Open app, go to assistant
3. Type: "marca todas las tareas R4Zebra como completadas"
4. Verify card is fully Spanish:
   - Header: "Esto es lo que cambiaría:" or similar Spanish header
   - Summary: "Completar N tarea(s)"
   - Per-task lines: "Completar: <title>"
   - Confirm: "Confirma para aplicar, o ignora para descartar."
5. Tap "Aplicar" (Apply) button
6. Verify feedback shows "Aplicado" line (e.g., "Aplicado N cambio(s).")
7. Tap "Deshacer" (Undo) button
8. Verify DB returns to baseline: 228 tasks / 191 open / 37 done
9. Dismiss leg: propose another bulk action, tap "Descartar" (Dismiss), verify feedback shows "Descartado."

[7] Next: push once, then STOP.
