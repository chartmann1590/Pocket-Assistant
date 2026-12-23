# Round 4p — Fix bulk-plan recurrence="none" normalization to resolve targets

Status: in-progress  
Start: 2026-12-23 after 0254028 (round-4o complete)  
Model: bhumc/qwen4-35b-nod (text only). Branch: laura/offline-ai-tasks. One push at end.

## Defect (proven on device, Sakura's Pixel 8 Pro, Dec 23 10:05 EST, build 0254028)

Device evidence:
- User: "mark all R4Zebra tasks done"
- Logcat: Bulk plan prompt length=5079 chars, est 1831 tokens (max 3175), candidates=3, includeCandidates=true
- Model raw output (286 chars; log truncated mid-second-target): `{"reply":"Marking 2 R4Zebra tasks done.","ops":[{"verb":"complete","targets":[{"selector":"T1","recurrence":"none"},{ ... }]}`
- App failure: "Operation 1: target mixes explicit indices with a recurrence filter; pick one. Nothing was changed."
- No preview card appeared; DB stayed 228 / 191 open / 37 done (honest failure, zero mutations — correct and must stay)

Root cause: The model addressed the first candidate with `{"selector":"T1","recurrence":"none"}` (which normalizes to indices=["T1"] + recurrence="none"). In round-4o, the mixing check was relaxed to allow indices + selector/text via intersection. However, the check at BulkTaskExecutor.kt:160-166 still rejects ANY target carrying indices AND a recurrence field — even when that recurrence value is "none" (which means NO recurrence filter, just a default the model pads targets with).

The parser's normalizeTarget (BulkTaskPlanParser.kt:68-73) folds T-index-shaped selectors into indices BEFORE validation, so `{"selector":"T1","recurrence":"none"}` becomes `{indices=["T1"], recurrence="none"}`. The executor then sees both indices AND a non-blank recurrence field and rejects it.

This is the same schema-variance seam as 4l/4n/4o: the 1.5B model is inconsistent about which fields it emits; the app must normalize safely instead of failing a plan whose intent is unambiguous.

## Plan

1. **Write progress file** (this file) — DONE
2. **Read context files** (BRIEF-laura.md, round-4o.md, BulkTaskPlanParser.kt, BulkTaskExecutor.kt, TaskSelectorEvaluator.kt, BulkTaskMixedModeTest.kt) — DONE
3. **Identify the exact validation site**:
   - Parser: BulkTaskPlanParser.kt:100 calls normalizeTarget, which folds "T1" → indices=["T1"] but keeps recurrence="none"
   - Executor: BulkTaskExecutor.kt:160-166 checks `hasIndices && hasOnlyRecurrence` where `hasOnlyRecurrence = target.recurrence.isNotBlank() && target.selector.isBlank() && target.text.isBlank()` — this rejects indices + recurrence even when recurrence="none"
   - The fix: normalize "none" away during target normalization BEFORE any mixing validation
4. **Write unit tests first** (TDD, in BulkTaskMixedModeTest.kt or a new test file):
   - Test 1: Device's exact target `{"selector":"T1","recurrence":"none"}` in a 3-target T-index plan resolves exactly the 3 R4Zebra candidates
   - Test 2: `{"indices":["T1","T2","T3"],"recurrence":"none"}` resolves the same 3
   - Test 3: `{"indices":["T1","T2","T3"],"recurrence":"yearly"}` where Zebras are non-recurring → empty intersection → honest per-target failure, zero mutations
   - Test 4: `{"indices":["T1","T2","T3"],"recurrence":"annual"}` where T3 IS annual → resolves only T3
   - Test 5: Filter-only recurrence target (no indices) still works as before (no regression)
   - Test 6: Existing 4n/4o shapes still pass (selector text, indices+text, etc.)
   - Test 7: Every few-shot example in the bulk prompt fed through the real parser
5. **Implement the fix**:
   - In BulkTaskPlanParser.normalizeTarget or a new normalization step, strip `recurrence="none"` (case-insensitive) so it becomes empty/absent BEFORE the target reaches the executor's mixing check
   - Keep genuine recurrence filters ("annual", "any") as-is; only "none" means no restriction
   - If a target carries indices AND a GENUINE recurrence filter, resolve by intersection (as 4o did for selector/text)
   - Empty intersection → honest per-target failure with plain-language message (no "pick one"), zero mutations for that target
   - Multi-target T-index shape `[{"selector":"T1"},{"selector":"T2"},{"selector":"T3"}]` must keep working (each has recurrence="none", which normalizes away)
6. **Prompt side** (PromptFactory.kt):
   - Tighten the bulk-plan prompt/few-shot so targets omit recurrence field unless user asked to filter by recurrence
   - Add explicit example showing no recurrence field when not filtering by it
   - Ensure every few-shot example parses cleanly through the real parser (regression test)
7. **Check the assistant reply text path**:
   - The model's self-reported count in reply ("Marking 2" for 3 real tasks) must not reach the user as the count anywhere
   - Preview card already leads with the executor's resolved count (round-4m fix at ViewModels.kt:840-848)
   - Verify the card text path doesn't echo the model's number; if it does, replace with resolved count or drop the number
8. **Run full gate**: `./gradlew testDebugUnitTest testDebugBridgeContract lintDebug assembleDebug`
   - Counts counted from test XML
   - If full unit suite hangs, run classes in isolation and report that
9. **Commit** per logical group:
   - Commit 1: Tests (before code changes)
   - Commit 2: Parser normalization fix
   - Commit 3: Executor intersection logic for genuine recurrence filters
   - Commit 4: Prompt tightening + few-shot examples
   - Commit 5: Progress file with findings, gate results, device steps
10. **Push ONCE**
11. **STOP** — do not start next milestone

## Findings (filled during work)

- Root cause confirmed: BulkTaskExecutor.kt:160-166 rejects targets with indices + recurrence field even when recurrence="none"
- The parser's normalizeTarget (BulkTaskPlanParser.kt:68-73) folds "T1" → indices=["T1"] but keeps recurrence="none"
- TaskSelectorEvaluator.resolve (TaskSelectorEvaluator.kt:72-81) treats recurrence="none" as a filter that matches tasks with recurrence IS NULL OR "NONE"
- The fix: strip recurrence="none" during normalization so it becomes empty/absent, then the mixing check won't fire
- Round-4o already added intersection logic for indices + selector/text at BulkTaskExecutor.kt:109-125
- For genuine recurrence filters with indices, we need similar intersection logic
- The "any" recurrence value is already handled by the evaluator (TaskSelectorEvaluator.kt:76)

## Gate results (filled at end)

- testDebugUnitTest: TBD
- testDebugBridgeContract: TBD
- lintDebug: TBD
- assembleDebug: TBD

## Device steps for Sakura (filled at end)

1. Open the assistant on the reseeded 228-task baseline (R4Zebra alpha/beta/gamma all open)
2. Send exactly: "mark all R4Zebra tasks done"
3. Verify the preview card appears with "Complete 3 task(s)" (the resolved count, not the model's self-reported "2")
4. Verify the card lists the 3 R4Zebra tasks with their real titles
5. Tap Confirm to apply, then verify in the task list that all 3 R4Zebra tasks are marked done
6. Verify the DB shows 188 open / 40 done
7. Tap Undo and verify the 3 tasks return to their previous open state
8. Verify the DB returns to 191 open / 37 done
9. (Optional) Test the restart-undo and reopen legs from round 4m's steps