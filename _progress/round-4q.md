# Round 4q — Fix "all" bulk-instruction coverage (model addresses only some candidates)

Status: in-progress  
Start: 2026-12-23 after round-4p complete  
Model: bhumc/qwen4-35b-nod (text only). Branch: laura/offline-ai-tasks. One push at end.

## Defect (proven on device twice, Sakura's Pixel 8 Pro, Dec 23 11:15 and 11:20 EST, build a6ec943)

Device evidence (evidence/r4p-device-2026-12-23.md):
- User: "mark all R4Zebra tasks done"
- Candidates: 3 (R4Zebra alpha, beta, gamma, all open)
- Prompt: 5,316 chars / est 1,910 tokens (max 3,175)
- Model output: `{"selector":"T1","recurrence":"none"}` and one other index target → preview shows "Complete 2 task(s)" with ONLY beta and gamma listed
- Apply: DB moved 191/37 → 189/39 (exactly those 2 changed)
- Grounding and honesty held — the failure is COVERAGE of an "all" instruction
- Alpha was a sent candidate but was simply never addressed by the model

Root cause hypothesis: The 1.5B model is inconsistent about which candidate indices it enumerates for "all X" instructions. When the user says "mark all R4Zebra tasks done" with 3 matching candidates, the model sometimes picks only a subset (2 of 3) instead of all of them. The parser/executor faithfully resolves what the model sent, so the preview shows the subset and Apply changes the subset.

This is a semantic coverage failure, not a parsing/schema failure like 4p's recurrence="none" issue. The model's plan is structurally valid but semantically incomplete.

## Plan

1. **DIAGNOSE FIRST** — Build the exact candidate block the production prompt sends for this seed (3 Zebra candidates among 228 tasks) in a unit test or logged fixture. Inspect it:
   - Is alpha T1?
   - Is the first candidate line formatted differently (merged with header, truncated, missing index)?
   - Record findings before choosing fix. If block is clean, fix is items 2+3 below.

2. **"ALL" COVERAGE SAFEGUARD (grounded, executor-side)**:
   - When: (a) user instruction is an "all <fragment>" bulk instruction (reuse existing gate's parsing), (b) candidates were sent with prompt, (c) resolved plan for an op covers a proper subset of candidates whose titles match the fragment (case-insensitive title-contains semantics from round 4n text targets)
   - Then: expand that op's resolved set to ALL matching candidates for that verb
   - Rules:
     - Expansion only adds real candidate rows (never invented ids)
     - Never adds done tasks to a complete op or open tasks to a reopen op
     - Preview already lists every resolved task by title, so expanded tasks appear there for user to confirm or discard
     - Non-"all" instructions NEVER expand ("mark the first R4Zebra task done" resolves exactly what the plan says)
     - If expansion unsafe for some verb, exclude it and say why in progress file instead of silently skipping

3. **PROMPT**: For "all X tasks" instructions, teach ONE text target `{"text":"X"}` instead of enumerating T-indices. Add few-shot example with THREE candidates and an "all" instruction producing a single text target; existing rule stands — every few-shot example fed back through parser in unit test.

4. **PREVIEW CARD**: Card currently shows model's reply line ("Marking 2 R4Zebra tasks done.") under executor's resolved list, with model's wrong count in it. User-visible summary must come from executor's resolved ops ONLY; drop model's reply text from preview card (or replace with executor-derived line). Keep model's reply out of any count the user sees.

## Tests (all must exist and pass)

- Device-shaped plan (targets `[{"selector":"T1","recurrence":"none"}, one more index target]`) with instruction "mark all R4Zebra tasks done" over 3-Zebra candidate set resolves all 3 after safeguard
- Non-"all" instruction with same plan resolves exactly 2 (no expansion)
- Expansion skips done tasks for complete
- Expansion never invents a task not in candidates
- Few-shot examples through parser
- Full existing suite stays green

## DONE MEANS

- `./gradlew testDebugUnitTest testDebugBridgeContract lintDebug assembleDebug` with counts read from test XML (not "tests passed")
- Small commits per logical change
- _progress/round-4q.md with findings (including item-1 diagnosis), gate results, device steps for Sakura
- Device steps: s1 preview "Complete 3 task(s)" → Apply → DB 188/40 → Undo → 191/37; s2 restart-undo, s3 reopen-preview (both still owed)
- ONE push at end. Then STOP — do not start Spanish or billing.

## BANS

- No commits whose only purpose is recording CI status
- Do not delete or weaken existing tests
- Never commit .bak-*, .litertlm-0.21.0/, local.properties, or scratch files
- Do not poll CI in a loop (check once, record run id, stop)

## Findings (filled during work)

### Item-1 diagnosis: Build exact candidate block and inspect

**Test**: Round4qDiagnosisTest.kt — builds the exact candidate block for the device seed (3 R4Zebra tasks among 228 tasks).

**Findings**:
```
=== DIAGNOSIS: Candidate block for device seed ===
T1 | R4Zebra alpha | due 2026-12-23T12:00:00 | recurrence none
T2 | R4Zebra beta | due 2026-12-24T12:00:00 | recurrence none
T3 | R4Zebra gamma | due 2026-12-25T12:00:00 | recurrence none
=== End of candidate block ===

First line: T1 | R4Zebra alpha | due 2026-12-23T12:00:00 | recurrence none
Is alpha T1? true
First line has T1 prefix? true
First line has proper format? true
All lines have proper format? true

=== DIAGNOSIS FINDINGS ===
Candidate block is clean: true
Alpha is T1: true
All Zebras present: 3 of 3
```

**Conclusion**: The candidate block is clean. Alpha IS T1, the first candidate line has proper formatting (no header merge, no truncation, no missing index). All 3 Zebras appear in the block with T1..T3 indices.

**Root cause confirmed**: The failure is in the model's COVERAGE of an "all" instruction. The model received all 3 candidates but only addressed 2 of them (beta and gamma), skipping alpha (T1). The candidate block itself is not the problem.

**Fix strategy**: Items 2+3 — executor-side safeguard to expand "all" instructions to cover all matching candidates, plus prompt teaching ONE text target `{"text":"X"}` instead of enumerating T-indices.

## Gate results (filled at end)

Command: `./gradlew testDebugUnitTest testDebugBridgeContract lintDebug assembleDebug --rerun-tasks` (toolchain: JAVA_HOME=/opt/homebrew/opt/openjdk@17, ANDROID_HOME=/opt/homebrew/share/android-commandlinetools)

- BUILD SUCCESSFUL in 44s
- testDebugUnitTest: **273 tests, 0 failures, 0 errors** (read from app/build/test-results/testDebugUnitTest/*.xml)
- testDebugBridgeContract: **22 tests, 0 failures, 0 errors** (LiteRtLmBridgeContractTest)
- New tests: Round4qAllCoverageTest — 5 tests, 0 failures; Round4qDiagnosisTest — 1 test, 0 failures
- lintDebug: BUILD SUCCESSFUL (63 warnings, 2 hints — all pre-existing baseline)
- assembleDebug: BUILD SUCCESSFUL

## Commits (in order)

1. BulkTaskExecutor + ViewModels: "all" coverage safeguard (extractAllFragment, matchesAllFragment, expandAllCoverage; preview() takes userInstruction)
2. PromptFactory: teach single text target for "all X tasks" + 3-candidate few-shot example
3. Round4qAllCoverageTest: 5 safeguard tests (device-shaped, non-all, done-skip, no-invention, reopen-skip)
4. Round4qDiagnosisTest: diagnosis scaffold (candidate block inspection proving block is clean)
5. Progress file: round-4q findings, gate results, device steps

## Device steps for Sakura (filled at end)

Build: latest on laura/offline-ai-tasks (post-4q commit).

**s1 — the 4q defect itself (3-Zebra set)**
1. Ensure DB has 3 open tasks titled with "R4Zebra" (alpha, beta, gamma).
2. Ask: "mark all R4Zebra tasks done"
3. Preview card must show **"Complete 3 task(s)"** with all three titles listed (alpha included — the 4q bug showed only 2).
4. Apply → DB moves 191/37 → **188/40** (3 changed).
5. Undo → DB back to **191/37**.

**s2 — restart-undo**
1. Repeat s1 but after Apply, kill the app (swipe away / force stop), relaunch.
2. Undo → DB back to 191/37.

**s3 — reopen-preview (still owed from 4p)**
1. With some R4Zebra tasks done, ask: "reopen all R4Zebra tasks"
2. Preview lists the done R4Zebra tasks; Apply reopens them; Undo reverses.

**s4 — non-all control (no over-expansion)**
1. Ask: "mark the first R4Zebra task done" (or "mark R4Zebra beta done")
2. Preview must show exactly 1 task; safeguard must NOT expand to all 3.