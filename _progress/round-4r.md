# Round 4r — Fix quantifier-blind text-target resolution

Status: complete (2026-12-23)
Start: 2026-12-23 after round-4q complete
Model: bhumc/qwen4-35b-nod (text only). Branch: laura/offline-ai-tasks. One push at end.

## Defect (proven on device, Sakura's Pixel 8 Pro, Dec 23 ~11:40 EST, post-4q build)

Device evidence (4q device steps s4, still owed from 4q):
- User: "mark the first R4Zebra task done"
- Candidates: 3 (R4Zebra alpha T1, beta T2, gamma T3, all open)
- Model emitted bare text target `{"text":"R4Zebra"}` instead of `{"indices":["T1"]}`
- Executor resolved ALL 3 (text target matched all 3), contradicting the user's "first"
- Preview showed "Complete 3 task(s)" — user wanted 1

Root cause: The executor has no quantifier awareness. It treats every text target identically
— there is no distinction between "all X" (expand to all) and "the first X" / "mark X done"
singular instructions (should resolve exactly 1). The model's reply was also wrong ("Marking 3
tasks done") but the executor's resolution is the authoritative source.

Additionally, the preview card shows the model's reply line (e.g., "Marking 1 task done") above
the executor's resolved list (e.g., "Complete 3 task(s)") — the user sees contradictory counts.

## Plan

### 1. Quantifier detection (executor-side)

Add `extractQuantifier(instruction: String): QuantifierType` to `BulkTaskExecutor`:

```
enum class QuantifierType { ALL, SINGULAR, AMBIGUOUS }
```

Rules (conservative, ordered):
- **ALL**: instruction contains "all" as a word boundary → 4q safeguard applies (expand to all matching)
- **SINGULAR**: instruction contains "first", "the <singular noun>", "one", or a singular referent
  pattern (e.g., "mark X done" where X is a single task title) → resolve to first match only
- **AMBIGUOUS**: everything else (no "all", no singular marker) → resolve to first match only
  (conservative: never silently expand)

Key insight: The executor must NEVER silently expand beyond what the model addressed UNLESS
the instruction clearly says "all". Singular and ambiguous both resolve to first match only.

### 2. Text-target resolution change

When quantifier is SINGULAR or AMBIGUOUS:
- Text targets resolve to the FIRST candidate in candidate order (T1, not sorted by ID)
- This is different from 4q's "all" safeguard which expands to all matching

When quantifier is ALL:
- 4q's `expandAllCoverage()` safeguard applies (existing behavior, must NOT regress)

Implementation approach:
- After resolving targets via indices or selectors, check the quantifier
- If SINGULAR/AMBIGUOUS and the op was resolved by text target (no indices), trim to first match
- If indices were used, respect what the model addressed (no trimming)

### 3. Prompt update

Add few-shot pair to `PromptFactory.taskPlan()`:
- "mark all R4Zebra tasks done" → `{"text":"R4Zebra"}` (single text target, app expands)
- "mark the first R4Zebra task done" → `{"indices":["T1"]}` (T-index for singular)

This teaches the model the distinction. The executor-side quantifier check is the safety net.

### 4. Preview card fix

Remove `plan.reply` from `bulkPreviewCardText()` in `ViewModels.kt`:
- Card shows only executor-resolved `summary` + `changes` list
- Model's reply stays in chat above the card (not removed from chat, just from card)
- This eliminates the contradictory counts (model's "Marking 1" vs executor's "Complete 3")

### 5. Tests (Round4rQuantifierTest.kt)

Device-shaped R4Zebra scenarios:
1. **all=3**: "mark all R4Zebra tasks done" with 3 candidates → resolves 3 (4q safeguard, regression test)
2. **first=1**: "mark the first R4Zebra task done" with bare text target → resolves 1 (first candidate T1)
3. **reopen singular=1**: "reopen the first R4Zebra task" with bare text target → resolves 1
4. **ambiguous=1**: "mark R4Zebra tasks done" (no quantifier) with bare text target → resolves 1 (first match, not all)
5. **no expansion for singular**: verify SINGULAR quantifier never triggers expandAllCoverage

Also: few-shot parser test — feed the prompt examples through `BulkTaskPlanParser` to verify they parse.

## DONE MEANS

- `./gradlew testDebugUnitTest testDebugBridgeContract lintDebug assembleDebug` with counts read from test XML (not "tests passed")
- Small commits per logical change
- _progress/round-4r.md with findings, gate results, device steps for Sakura
- Device steps: s1 "mark the first R4Zebra task done" → preview "Complete 1 task(s)" → Apply → DB 191/37 → 190/38 → Undo → 191/37; s2 "mark all R4Zebra tasks done" → preview "Complete 3 task(s)" (4q regression); s3 preview card shows only executor summary, no model reply line
- ONE push at end. Then STOP.

## BANS

- No commits whose only purpose is recording CI status
- Do not delete or weaken existing tests
- Never commit .bak-*, .litertlm-0.21.0/, local.properties, or scratch files
- Do not poll CI in a loop (check once, record run id, stop)

## Findings (filled during work)

- Root cause confirmed: executor had zero quantifier awareness — every text target expanded
  to all matches. Model reply was also wrong, but the executor is the authority.
- Fix 1 (executor): `extractQuantifier(instruction)` -> ALL | SINGULAR | AMBIGUOUS.
  Bilingual (app is EN/ES): ALL = `\b(all|every|each|tod[oa]s?|cada)\b` (mirrors
  ViewModels.kt ~720 Spanish bulk-intent precedent); SINGULAR = first/primera/primero/the/one.
  `preview()`: non-ALL + no indices + text targets -> trim to FIRST candidate in candidate
  order (T1..Tn, not sorted by ID). Indices always respected. AMBIGUOUS == SINGULAR
  behaviorally (first match), so only the ALL check matters.
- Fix 2 (prompt): few-shot pair in both `taskPlan()` branches — "mark all R4Zebra tasks done"
  -> single text target; "mark the first R4Zebra task done" -> `{"indices":["T1"]}`.
  Existing parser tests (everyFewShotExampleParsesCleanly etc.) cover the new example.
- Fix 3 (preview card): `bulkPreviewCardText()` drops plan.reply entirely — card shows
  executor-resolved summary + changes only, killing the contradictory-counts display.
- Scope note: 4q's `extractAllFragment` stays English-only ("all " prefix) — pre-existing,
  device-proven code untouched; Spanish "todas las tareas" works via text-target
  all-matches + the bilingual ALL quantifier. Logged as follow-up.

## Gate results (filled at end)

- BUILD SUCCESSFUL 2026-12-23 (`testDebugUnitTest testDebugBridgeContract lintDebug assembleDebug`).
- Unit tests: 282 run / 0 failures / 0 errors (counts read from test XML; was 270 pre-4r,
  +9 Round4rQuantifierTest, +3 Round4rPreviewCardTest in BulkTaskApplierTest).
- lintDebug: 63 warnings / 2 hints — all pre-existing baseline.
- assembleDebug: OK. Bridge contract: OK.

## Commits (in order)

- 0c62464 Round4r: quantifier-aware text-target resolution (EN/ES) + 9 tests
- 0c47aec Round4r: prompt few-shot pair for singular vs 'all' targets
- 337b16c Round4r: preview card drops model reply line
- c876052 Progress file: round-4r complete


## Device steps for Sakura (filled at end)

- s1: "mark the first R4Zebra task done" -> preview "Complete 1 task(s)" -> Apply ->
  DB 191/37 -> 190/38 -> Undo restores 191/37.
- s2: "mark all R4Zebra tasks done" -> preview "Complete 3 task(s)" (4q regression).
- s3: preview card shows no model-reply line under the summary.

## Follow-ups

- 4q extractAllFragment is English-only; consider a bilingual fragment extractor later.

## CI

- Push 2026-12-23 19:29 UTC (6c59c7a..885a1a5). Run ids 51419237012 (Build and release),
  51419237094 (Tests) — in_progress at push+35s. Checked once, no polling per rules.
