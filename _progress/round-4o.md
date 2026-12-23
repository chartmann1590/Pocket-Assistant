# Round 4o — Fix bulk-plan validation for mixed indices + selector/text targets

Status: complete  
Start: 2026-12-23, after c9e99c4 (round 4n complete)  
Model: bhumc/qwen4-35b-nod (text only). Branch: laura/offline-ai-tasks. One push at the end.

## Defect (proven on device, Sakura's Pixel 8 Pro, Dec 23 05:12 EST, build c9e99c4)

Device evidence:
- User: "mark all R4Zebra tasks done"
- Logcat: Bulk plan prompt length=5078 chars, est 1831 tokens (max 3175), candidates=3, includeCandidates=true
- Model raw output (286 chars; log truncated mid-second-target): `{"reply":"Marking 2 R4Zebra tasks done.","ops":[{"verb":"complete","targets":[{"selector":"T1","recurrence":"none"},{ ... }]}`
- App failure: "Operation 1: target mixes explicit indices with selector filters; pick one. Nothing was changed."
- No preview card appeared; DB stayed 228 / 191 open / 37 done (honest failure, zero mutations — correct and must stay)

Root cause: The model addressed the first candidate with `{"selector":"T1","recurrence":"none"}` (which normalizes to indices=["T1"] + recurrence field). In a later target of the same plan, it combined explicit indices with a selector/text filter in ONE target. The executor's mixing check (BulkTaskExecutor.kt:135-144) rejects any target carrying both indices AND selector/recurrence fields. The 1.5B model is inconsistent about addressing modes between runs; the app must normalize safely instead of failing a plan whose intent is unambiguous.

## Plan

1. **Create progress file** (this file) — DONE
2. **Read context files** (BRIEF-laura.md, round-4n.md) — DONE
3. **Understand current resolution flow** — read BulkTaskPlanParser.kt, TaskSelectorEvaluator.kt, BulkTaskExecutor.kt, BulkTaskOpsTest.kt, PromptFactory.kt — DONE
4. **Write unit tests** (before code changes):
   - Test 1: Target `{"indices":["T1","T2","T3"],"selector":"R4Zebra"}` against candidates "R4Zebra alpha/beta/gamma" plus one unrelated candidate → resolves exactly the 3 Zebras (intersection)
   - Test 2: Target `{"indices":["T4"],"text":"R4Zebra"}` where T4 is unrelated → empty intersection → honest per-target failure, zero mutations
   - Test 3: Multi-target plan `[{"selector":"T1"},{"selector":"T2"},{"selector":"T3"}]` still resolves the 3 candidates (no regression)
   - Test 4: The 4n shapes still pass: `{"selector":"R4Zebra"}` resolves 3; `{"selector":"NoSuchThing"}` fails honestly
   - Test 5: Every few-shot example in the bulk prompt fed through the real parser in a test (regression)
   - Test 6: Existing BulkTaskOpsTest / BulkTaskApplierTest / BulkTaskTitleFragmentTest / parser tests all still pass
5. **Implement the fix** in BulkTaskExecutor.kt (the mixing check lives there, not in the parser):
   - When a single target carries BOTH explicit indices AND a selector/text filter, resolve deterministically by INTERSECTION: the target resolves to exactly those indexed candidates that ALSO match the selector/text filter
   - Use the same matching semantics as the filter-only path (TaskSelectorEvaluator.resolve), including the 4n title-fragment rule
   - If the intersection is empty, the target fails honestly per-target with a plain-language message (no data-class toString, no "pick one")
   - Never union the two sets, never silently drop the filter, never silently drop the indices
   - The multi-target T-index shape (one target per candidate with selector "T1"/"T2") must keep working
6. **Prompt side** (PromptFactory.kt):
   - Tighten the bulk-plan prompt/few-shot so each target uses exactly ONE addressing mode (indices OR selector/text)
   - Make every few-shot example parse cleanly through the real parser (feed them back in a test, as before)
7. **Check the assistant reply text path**:
   - The model's self-reported count in `reply` ("Marking 2" for 3 real tasks) must not reach the user as the count anywhere
   - Preview card leads with the executor's resolved count (round-4m fix already in place at ViewModels.kt:840-848)
   - Check the assistant reply text path too and, if it echoes the model's number for a bulk plan, replace it with the resolved count or drop the number
8. **Run full gate**: `./gradlew testDebugUnitTest testDebugBridgeContract lintDebug assembleDebug`
   - Counts counted from the test XML
   - If the full unit suite hangs in Gradle's TestFailureMapper, run classes in isolation and report that
9. **Commit** per logical group
10. **Update progress file** with findings, gate results, device steps
11. **Push ONCE**
12. **STOP** — do not start next milestone (Spanish, billing, etc.)

## Findings (filled during work)

- Root cause confirmed: BulkTaskExecutor.kt:135-144 rejects targets with both indices AND selector/recurrence fields
- The parser's normalizeTarget (BulkTaskPlanParser.kt:68-73) folds T-index-shaped selectors into indices BEFORE validation, so a target `{"selector":"T1","recurrence":"none"}` becomes `indices=["T1"], recurrence="none"` — which the executor then rejects as "mixing"
- The mixing check is too strict: it should allow indices + selector/text when the intent is clear (intersection), not reject outright
- Prompt few-shot examples do not demonstrate the mixed-mode case, so the model has no guidance on how to express "these specific indices, but only if they match this filter"
- The card text path (ViewModels.kt:840-848) already leads with the resolved summary and drops digit-bearing model replies, so that part is correct
- **TDD verification**: Wrote 6 tests in BulkTaskMixedModeTest.kt. Ran before fix: 2 tests fail as expected (mixedIndicesAndSelectorResolvesByIntersection, mixedIndicesAndTextWithEmptyIntersectionFailsHonestly). 4 tests pass (regression tests for multi-target T-index shape, title fragment selector, empty intersection, and few-shot examples).

## Gate results (filled at end)

- testDebugUnitTest: 259 tests, 0 failures (6 new BulkTaskMixedModeTest tests pass, all existing tests pass)
- testDebugBridgeContract: PASS
- lintDebug: PASS (63 warnings, 2 hints, all filtered by baseline; no new warnings from this change)
- assembleDebug: PASS (APK built successfully)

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

Commit: aa5985a (pushed to origin laura/offline-ai-tasks)