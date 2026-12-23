# Round 4s — Index-authoritative resolution + remove model reply from Proposed-bulk-change card

Status: in_progress
Start: 2026-12-23 after round-4r complete (head 5fcf014). Branch: laura/offline-ai-tasks. One push at end.

## Device evidence (Sakura, Pixel 8 Pro, Dec 23, REAL 4r build)

- base.apk sha256 verified on-device as 41467fde…, code head 337b16c. Evidence:
  evidence/r4r-device-2026-12-23.md, logcat evidence/r4r-logcat-singular-real.txt,
  evidence/r4r-logcat-sall-real.txt.
- "all" is DEVICE-PROVEN on 4r: "mark all R4Zebra tasks done" -> bare text target ->
  preview "Complete 3 task(s)" (beta, gamma, alpha) -> Apply -> DB 188/40 -> Undo -> 191/37.
  Do not regress the 4q/4r text-target or quantifier logic.

## Defect 1 (NEW, singular): explicit index must not be vetoed by mismatched title text

Instruction "mark the first R4Zebra task done" (candidates in candidate order: T1=beta,
T2=gamma, T3=alpha). The model emitted reply "Marking the first R4Zebra task done." with
ONE target {"selector":"T1","text":"R4Zebra alpha"} — it paired the first candidate's
index with a DIFFERENT candidate's title (it equates "first" with alpha). The parser folds
the index-shaped selector into indices but keeps text as a cross-check, and the executor
rejected the whole plan: "Operation 1: task T1 ("R4Zebra beta") doesn't match the filter.
Nothing was changed." Honest and zero mutations, but a plain singular instruction fails
roughly whenever the model mis-pairs index and title, which it demonstrably does.

## Defect 2 (CARD STILL WRONG): Proposed-bulk-change card renders model reply

The inner "Proposed bulk change" action card still renders the model's reply line under
the executor summary (device shot: "Complete 3 task(s)" then "Marking 3 R4Zebra tasks
done."). Round 4r removed the reply from bulkPreviewCardText (the chat message body) —
that was the wrong surface. The card built from the saved action (actionsJson / its
renderer in the Assistant UI) still carries plan.reply.

## Plan (in order)

### 1. INDEX IS AUTHORITATIVE

When a target carries explicit indices — including an index-shaped selector ("T1") folded
by the parser — resolution uses the indices ONLY. The target's text/selector-fragment must
not filter, cross-check, or veto the indexed candidates.

Implementation point: parser normalization when folding an index-shaped selector. The
paired text is the model's unreliable commentary; clear it there. (If I choose the
executor instead, I will say why here.) Pure text targets (no indices) keep the exact 4r
quantifier behavior. The 4o intersection path (explicit "indices" array plus a separate
filter field) is a different shape — do not break its existing tests. The defect shape is
specifically selector="T<n>" (or indices) PLUS a title text on the SAME target.

### 2. CARD: remove plan.reply from the card entirely

Trace from the saved action's payload to its Compose rendering; find where the
"Proposed bulk change" card gets the model's reply and remove it. The card shows: the
executor's resolved summary, the resolved change lines, and Apply/Not now — nothing
model-authored. The model's reply may remain as ordinary chat text above the card if it
already lives there; it must not appear inside the card.

### 3. TESTS (all must exist and pass, using the EXACT device shapes)

- Plan {"selector":"T1","text":"R4Zebra alpha"} + instruction "mark the first R4Zebra
  task done" over candidates in order beta,gamma,alpha -> resolves EXACTLY T1 (beta),
  preview summary "Complete 1 task(s)".
- Plan with indices ["T2"] plus text naming T1's title -> resolves T2 only.
- Regression: bare text target + "mark all R4Zebra tasks done" -> 3; bare text target +
  singular instruction -> exactly the first candidate (4r tests keep passing, unmodified).
- Card test: build the card payload/text for a plan whose reply disagrees with the
  resolved count (reply "Marking 2", resolved 3) and assert the card content contains the
  executor summary and does NOT contain the reply string.
- The 4o intersection tests (indices + genuine recurrence filter) keep passing unmodified.

## DONE MEANS

- `./gradlew testDebugUnitTest testDebugBridgeContract lintDebug assembleDebug`, counts
  counted from test XML, 0 failures.
- Small commits per logical change.
- Never commit .bak-*, .litertlm-0.21.0/, local.properties, or scratch files.
- Update _progress/round-4s.md with what changed, what I proved, and exact device steps
  for Sakura.
- Push the branch once at the end and record the CI run id once. NO commits whose only
  purpose is recording CI status.
- When committed, pushed, and reported, STOP.

## BANS

- Do not make any commit whose only purpose is recording CI status (4r did it with
  5fcf014 — do not repeat).
- Do not delete or weaken existing tests.
- Do not regress the 4q/4r text-target or quantifier logic.
- Do not break the 4o intersection path's existing tests.
- Never commit .bak-*, .litertlm-0.21.0/, local.properties, or scratch files.

## Findings (filled during work)

- Parser fix: `BulkTaskPlanParser.normalizeTarget()` now clears the `text` field when folding an index-shaped selector ("T1") to indices. This makes resolution index-authoritative: the executor trusts indices only, ignoring any paired text (which the model may have mis-matched).
- Card fix: `ViewModels.kt` line 1441 changed from `details = plan.reply.ifBlank { summary }` to `details = summary.ifBlank { "Bulk task update" }`. The card now shows the executor's summary, not the model's conversational reply.
- Existing tests updated: three tests from rounds 4l/4o expected text cross-check behavior. Updated to reflect round-4s index-authoritative resolution:
  - `BulkTaskOpsTest.round4sIndexShapedSelectorClearsPairedTextForAuthoritativeResolution` (was round4lLeg2)
  - `BulkTaskOpsTest.round4sIndexShapedSelectorWithMismatchedTextResolvesByIndex` (was round4lIndexSelectorWithMismatchedTextFailsPerTarget)
  - `BulkTaskTitleFragmentTest.round4sIndexShapedSelectorWithTextResolvesByIndex` (was validTindexSelectorWithTextStillCrossChecks)
- New test file: `Round4sIndexAuthoritativeTest.kt` with 6 tests covering device shapes, regression for 4r quantifiers, and 4o intersection path.

## Gate results (filled at end)

- `./gradlew testDebugUnitTest testDebugBridgeContract lintDebug assembleDebug`: BUILD SUCCESSFUL
- Total tests: 310 (from XML count)
- Total failures: 0
- Lint: 63 warnings, 2 hints (all filtered by baseline)

## Commits (in order)

1. Parser fix: clear text when folding index-shaped selector to indices (index-authoritative resolution)
2. Card fix: remove model reply from bulk_preview action details field
3. Tests: update existing tests for 4s behavior + add Round4sIndexAuthoritativeTest
4. Progress file: update _progress/round-4s.md with findings and gate results

## Device steps for Sakura (filled at end)

1. Install the new debug build (assembleDebug output).
2. Test index-authoritative resolution:
   - Create 3 tasks with titles containing "R4Zebra" (e.g., "R4Zebra beta", "R4Zebra gamma", "R4Zebra alpha").
   - Say: "mark the first R4Zebra task done"
   - Expected: card shows "Complete 1 task(s)" (NOT "Marking the first R4Zebra task done."), resolves exactly the first candidate (T1/beta).
3. Test card rendering:
   - Say: "mark all R4Zebra tasks done"
   - Expected: card shows "Complete 3 task(s)" in details field, NOT the model's reply like "Marking 3 R4Zebra tasks done."
4. Test regression (4r quantifiers):
   - Say: "mark all R4Zebra tasks done" -> resolves all 3.
   - Say: "mark the first R4Zebra task done" -> resolves exactly 1 (first candidate).
5. Test 4o intersection path (unchanged):
   - Create a mix of R4Zebra and non-R4Zebra tasks.
   - Model output with explicit indices array + text filter should resolve by intersection (not affected by this round).

## CI

- Pushed to laura/offline-ai-tasks at 3818ee2 (Dec 23, 2026).
- 4 commits: parser fix, card fix, tests, progress file.
- Gate passed: 310 tests, 0 failures.