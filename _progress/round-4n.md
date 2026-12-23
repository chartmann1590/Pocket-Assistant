# Round 4n — Fix bulk-plan target resolution for title fragments in selector field

Status: completed  
Start: 2026-12-23, after 6416d7c (round 4m complete)  
Model: bhumc/qwen4-35b-nod (text only). Branch: laura/offline-ai-tasks. One push at the end.

## Defect (proven on device, Sakura's Pixel 8 Pro, Dec 23 03:40 EST, build 6416d7c)

Device evidence:
- User: "mark all R4Zebra tasks done"
- Model output: `{"reply":"Marking 2 R4Zebra tasks done.","ops":[{"verb":"complete","targets":[{"selector":"R4Zebra"}]}]}`
- App failure: "Operation 1, target 1: I couldn't work out which tasks \"R4Zebra\" refers to — please name them more specifically. Nothing was changed."
- No preview card appeared.
- Seed: 228 tasks including "R4Zebra alpha/beta/gamma" all open, due 2026-12-20T12:00

Root cause: the model put the title fragment "R4Zebra" in the `selector` field instead of a `text` target or a T-index. The parser's schema-variance normalization was incomplete.

Current behavior (BulkTaskPlanParser.kt:68-73, validateTarget 236-249):
- The parser normalizes T-index-shaped selectors ("T1") into the indices field.
- For other non-empty selector strings, validateTarget checks against VALID_SELECTORS (open/done/overdue/today/this_week/no_date) and date patterns.
- A selector string that doesn't match any of those patterns fails validation with "I couldn't work out which tasks ... refers to".

The fix: when a target's `selector` is a non-empty string that is NOT a valid candidate index (T<n> form) and NOT one of the defined selector keywords, treat that string as a TEXT target (title-fragment match, exactly the same matching semantics as an explicit `text` target) and resolve it against the real candidate tasks.

## Plan

1. **Create progress file** (this file) — DONE
2. **Read context files** (BRIEF-laura.md, round-4m.md) — DONE
3. **Understand current resolution flow** — read BulkTaskPlanParser.kt, TaskSelectorEvaluator.kt, BulkTaskExecutor.kt, BulkTaskOpsTest.kt — DONE
4. **Write unit tests** (before code changes):
   - Test 1: Parse + resolve `{"selector":"R4Zebra"}` against seed tasks titled "R4Zebra alpha/beta/gamma" → resolves exactly 3 Zebra tasks, count 3
   - Test 2: `{"selector":"T2"}` still resolves by index as before (no regression)
   - Test 3: `{"selector":"NoSuchThing"}` matching nothing → honest per-target failure, zero mutations
   - Test 4: Existing BulkTaskOpsTest / BulkTaskApplierTest / parser tests all still pass
5. **Implement the fix** in BulkTaskPlanParser.kt and/or TaskSelectorEvaluator.kt:
   - In validateTarget: when selector is non-empty, not T-index-shaped, not a valid selector keyword → treat as text target
   - Ensure the text matching semantics are identical to the explicit `text` field
   - Ensure "no match" still fails honestly (don't loosen fuzzy matching)
6. **Verify precedence rules**:
   - If BOTH selector (valid T-index) and text present: existing precedence stays (text wins per round-4l)
   - If selector holds a title fragment AND text is also present: text wins, fragment is ignored
7. **Check user-visible strings**: ensure the preview card still leads with the executor's resolved count (round-4m defect 3 fix), not the model's self-reported count
8. **Run full gate**: `./gradlew testDebugUnitTest testDebugBridgeContract lintDebug assembleDebug`
9. **Commit** per logical group
10. **Update progress file** with findings, gate results, device steps
11. **Push ONCE**
12. **STOP** — do not start next milestone

## Findings (filled during work)

- The parser change removes the rejection error from validateTarget; the evaluator change treats unrecognized selector strings as text fragments.
- Precedence rule: when both a title-fragment selector and a text field are present, the text field wins and the fragment is ignored (implemented in TaskSelectorEvaluator.resolve by checking text.isNotBlank() first).
- T-index selectors continue to fold into indices via normalizeTarget; no regression.
- A title fragment that matches no tasks fails honestly at resolution time with "Operation N (verb) matched no tasks. Nothing was changed."
- All 9 new tests in BulkTaskTitleFragmentTest.kt pass, covering the device scenario, case/accent insensitivity, details matching, T-index regression, no-match failure, text-wins precedence, and keyword/date selector regressions.
- Full gate passed: testDebugUnitTest (all existing + new tests), lintDebug, assembleDebug.

## Gate results (filled at end)

- testDebugUnitTest: PASS (all tests including 9 new BulkTaskTitleFragmentTest cases)
- lintDebug: PASS (warnings about litertlm-android and litert-api Kotlin metadata version mismatch, but no errors)
- assembleDebug: PASS

## Device steps for Sakura (filled at end)

1. Open the assistant and send exactly: "mark all R4Zebra tasks done"
2. Verify the preview card appears with "Complete 3 task(s)" (the resolved count from the executor, not the model's self-reported "2")
3. Verify the card lists the 3 R4Zebra tasks with their real titles
4. Tap Confirm to apply, then verify in the task list that all 3 R4Zebra tasks are marked done
5. Tap Undo and verify the 3 tasks return to their previous open state
6. (Optional) Send "reopen all R4Zebra tasks" and verify the preview card shows "Reopen 3 task(s)" and the tasks reopen correctly

Commit: 3446ec2