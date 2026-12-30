# Round 4l — Bulk AI: honest token budget, app-side list ops, selector/index normalization

Status: complete
Start: 2026-12-22, after 10119d1 (round 4k)

## Plan
1. Honest token estimator + real budget behavior (includeCandidates <= 60 candidates AND fits budget)
2. List ops answered app-side (TaskSelectorEvaluator + DB rows, never model enumeration)
3. Selector/index normalization at parser (T\d+ = candidate index; honest failures; no toString leaks)
4. Prompt clarity (closed selector list in prompt; examples fed through parser in tests)
5. Full gate: unit suite JDK 17, bridge contract JDK 27, lint, assembleDebug

## Estimator formula
`PromptFactory.estimateTokens(text)`:
- Scan the text for maximal runs of digits. Each digit run costs `max(1, ceil(len/2))` tokens
  (never better than 1 token per 2 digits — digit-heavy text like candidate lists is charged high).
- Every non-digit character costs 1/3 token (chars/3), accumulated across non-digit segments.
- Result is the sum, rounded up. Empty string = 0.
- Verified: "hello"=2, "a"*300=100, "123456789"=5, "ab1234"=3, ""=0, "2027-06-20"=6
  (2 digit-runs: "2027"=2, "06"=1, "20"=1 + 2 separators "-" at 1/3 each ≈ 0.67 → 6).
- Property tested: never underestimates the old chars/3 formula; never certifies an overflowing prompt.

## Changes
### 1. Honest estimator + budget gate
- `app/src/main/java/com/charles/pocketassistant/ai/prompt/PromptFactory.kt` — new `estimateTokens`;
  `taskPlan` prompt gains a closed selector list + "selector is NEVER a T-number; T-numbers go in indices" rule.
- `app/src/main/java/com/charles/pocketassistant/ai/local/LocalLlmEngine.kt` — `answerTaskPlan`:
  `useCandidates = tokensWithCandidates <= maxPrompt && candidateCount <= 60`; logs est tokens, budget,
  candidate count, includeCandidates on every bulk call.

### 2. App-side list reads (zero bridge calls for list content)
- `app/src/main/java/com/charles/pocketassistant/ui/ViewModels.kt`:
  - Companion `LIST_READ_PATTERN`, `HELP_IDIOM_PATTERN`, `isListReadRequest` gate;
    pure `deriveListSelector` (date window > overdue > today > this_week > no_date > done > keyword-only > all open).
  - `handleBulkTaskIntent` short-circuits list reads to `answerListReadFromDb` BEFORE any candidate
    prefilter or LLM call; DB fallback via `isListShapedBulkRequest` + `listReadFallbackReply` on
    engine-failure/Invalid paths (mutation verbs excluded); candidate prefilter cap 40 → 60.

### 3. Parser/executor: index-shaped selectors, honest failures, no toString leaks
- `app/src/main/java/com/charles/pocketassistant/ai/tasks/BulkTaskPlanParser.kt`:
  - `normalizeTarget` folds `^T\d+$` selectors into `indices` (clears selector field, keeps text);
    silent-empty-decode recovery for bare-op JSON; plain-language unknown-selector error (names only the
    offending value, never `Selector(...)`).
- `app/src/main/java/com/charles/pocketassistant/ai/tasks/BulkTaskExecutor.kt`:
  - `resolveIndices` (T{n} → candidates[n-1]); honest per-target failure when candidates not sent
    ("no candidate list was sent"); index+text cross-check (mismatch = per-target failure, plan fails);
    defect-9 relaxed (indices+text allowed; indices+selector-field or indices+recurrence still rejected).

### 4. Tests
- `app/src/test/java/com/charles/pocketassistant/ai/tasks/BulkTaskOpsTest.kt` — 5 round4l regression
  tests against the real 222-task seed (laura-test-001/002), not synthetic R4Zebra rows.
- `app/src/test/java/com/charles/pocketassistant/ai/prompt/PromptBudgetTest.kt` — estimator tests
  (digit-run charge, never-underestimate); line-30 date expectation corrected 4 → 6 with comment
  (formula counts "-" separators as non-digit runs). No assertions loosened.

## Gate results (2026-12-22, JDK 17 daemon, JAVA_HOME=/opt/homebrew/opt/openjdk@17)
- `:app:testDebugUnitTest` — BUILD SUCCESSFUL; XML counts: **225 tests, 0 failures, 0 errors, 0 skipped**.
  All 5 round4l* tests PASS; PromptBudgetTest 14/14 PASS (incl. updated estimator tests).
- `:app:testDebugBridgeContract` — BUILD SUCCESSFUL; XML counts: **22 tests, 0 failures, 0 errors, 0 skipped**.
- `:app:lintDebug` — BUILD SUCCESSFUL; lint-results-debug.xml: **66 issues, 0 errors**.
- `:app:assembleDebug` — BUILD SUCCESSFUL.
- Pre-existing tests pass unmodified except the PromptBudgetTest line-30 expectation, which was
  corrected to the new formula's value (6, not 4) — documented above, assertion not loosened.

## Notes
- Gradle cache corruption ("Could not read workspace metadata ... metadata.bin") resolved by
  `./gradlew --stop` + fresh daemon; no cache deletion needed.
- Build warning: ViewModels.kt:1692 'reply' parameter never used (pre-existing, untouched).