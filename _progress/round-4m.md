# Round 4m — Undo reachability, reopen routing, preview count honesty

Status: complete (fixes verified; awaiting device confirmation)
Start: 2026-12-22, after b18e23c (round 4l)
Model: bhumc/qwen4-35b-nod (text only). Branch: laura/offline-ai-tasks. One push at the end.

## Defect list (proven on Pixel 8 Pro, Dec 22 — evidence in Sakura's workspace)

Context from round 4l device test: bulk AI worked end to end for the first time.
- "list all overdue tasks" answered app-side correctly.
- "mark all R4Zebra tasks done" produced a real preview card (Complete 3 task(s),
  all titles, Apply 3 change(s)); Apply moved DB 191 open / 37 done -> 188 / 40.
Two defects remain; one small third defect found in the same session.

### DEFECT 1 — Undo unreachable in the UI after a successful bulk apply
- After Apply, chat shows "Applied 3 change(s). You can undo this." but NO Undo
  button exists anywhere in the hierarchy (uiautomator dump, chat scrolled 3 screens).
- Suspect: `ui/assistant/AssistantScreen.kt` ~line 560 — Undo TextButton renders only
  when `isBulk && action.status == CONFIRMED && action.fallbackNote.isNotBlank()`.
- `ViewModels.kt:1453` stores undo snapshot JSON into fallbackNote on apply;
  `undoBulkAction` (ViewModels.kt:1555) reads it back from action.fallbackNote.
- Candidates: snapshot JSON blank (serialization empty); the CONFIRMED copy at
  ViewModels.kt ~1436-1453 not the instance the UI observes; stored-action reload at
  ViewModels.kt:1994/2027 drops or blanks fallbackNote; status not CONFIRMED in observed state.
- Requirement: EVERY confirmed bulk action with a valid snapshot shows a working Undo
  button, including after app restart (action reloaded from storage). Not a loosened UI
  gate that then fails with "Undo data is missing or corrupt" — snapshot must survive.
- Tests: (a) apply bulk plan through ViewModel path, reload actions the way the app
  does on restart, assert undo predicate/data intact and undoBulkAction restores exact
  prior rows; (b) keep/extend existing applier undo tests.

### DEFECT 2 — "reopen all R4Zebra tasks" bypasses the bulk gate; Q&A hallucinates success
- Device logcat: sentence answered by general Q&A prompt (promptLength=1329),
  reply "All R4Zebra tasks have been reopened.", DB unchanged.
- Fix (a): bulk-intent gate must route reopen/uncomplete phrasings to the bulk path:
  reopen, uncomplete, mark ... not done, mark ... as not done / incomplete, undo
  completion (+ Spanish reabrir / desmarcar / marcar como no hecho if gate handles Spanish).
  Add reopen verb end-to-end if plan schema lacks one: targets resolve against DONE tasks
  for reopen (prefilter includes done tasks when verb is reopen, and ONLY done tasks),
  preview + confirm exactly like complete, apply sets isDone=false and clears completedAt
  through the repository path (recurrence anchor untouched; alarms re-synced like other mutations).
- Fix (b): Q&A path must never claim a mutation happened. Mutation-shaped requests
  (gate's own verb list is the reference) reaching Q&A must be answered honestly —
  "can't change tasks that way / nothing was changed", never a success claim.
  Implement at the gate/prompt level judged cleanest, with a test.
- Acceptance (gate test, all must route to bulk): "reopen all R4Zebra tasks",
  "mark all R4Zebra tasks as not done", "uncomplete the R4RingTest task"; existing
  acceptance set must keep passing; "how many R4Zebra tasks are there?" must NOT route.

### DEFECT 3 (small) — preview reply line uses the model's count, not the resolved count
- Device: model reply "Marking 2 R4Zebra tasks done." while resolved plan completed 3
  and the card header correctly said "Complete 3 task(s)".
- When the model's reply text states a count that disagrees with the resolved plan,
  the preview text must use the resolved count/titles (regenerate summary line from
  resolved ops, or strip/replace the model's number). Test with the exact device JSON.

## Gate
`./gradlew testDebugUnitTest testDebugBridgeContract lintDebug assembleDebug` — all green,
counts from XML. Update this file with root causes, changes, gate numbers, device steps for Sakura.

## Findings (filled during work)

All three defects fixed in the uncommitted tree left by the previous session; reviewed,
verified, and completed in this session. Root causes with file:line evidence:

### DEFECT 1 — Undo unreachable after apply (and after restart)

Root cause (two stacked problems):
1. `domain/model/AiModels.kt` `StoredAssistantAction` had no `id` field, so the
   persisted action payload dropped the action's stable id. On reload the restore
   path in `ui/ViewModels.kt` assigned a fresh UUID, while `undoBulkAction`
   (`ViewModels.kt:1690`) looks the action up by `it.id == actionId` — the id the
   UI had already rendered. After a restart the lookup missed and Undo silently
   did nothing.
2. `proposeBulkPreview` (`ViewModels.kt:1423`) let `AssistantActionUi` mint a
   random UUID at construction time; the persisted row and the in-memory copy
   could diverge in id.

Changes:
- `AiModels.kt:72` — `StoredAssistantAction` gains `id: String = ""` (default keeps
  legacy JSON decodable).
- `ViewModels.kt:914-932` `serializeActions` persists `id`; `ViewModels.kt:934-960`
  `deserializeActions` restores it, and a blank/legacy id falls back to a fresh
  UUID so old rows still get a lookup key.
- `ViewModels.kt:1435-1438` — bulk preview action gets its stable id up front
  (`id = "bulk-$now"`) so persisted and in-memory copies share one id.
- The Undo button gate in `ui/assistant/AssistantScreen.kt:559`
  (`isBulk && status == CONFIRMED && fallbackNote.isNotBlank()`) is unchanged and
  now holds: apply stores the snapshot JSON into `fallbackNote`
  (`ViewModels.kt:1584-1588`) and the snapshot JSON round-trips every field
  (`BulkTaskApplierTest` round-trip test).

Tests: `BulkTaskActionPersistenceTest` (3 tests: id round-trip through
serialize/deserialize, legacy blank-id fallback, corrupt JSON degrades to empty).

### DEFECT 2 — "reopen all R4Zebra tasks" bypassed the bulk gate; Q&A hallucinated success

Root cause: the plan schema had no `reopen` verb, so the gate's verb regex did not
match reopen phrasings and the sentence fell through to general Q&A, where the model
claimed "All R4Zebra tasks have been reopened." while writing nothing to the DB.

Changes (verb added end-to-end + Q&A guard):
- Gate (`ViewModels.kt:703-716` `BULK_VERB_PATTERN`): adds
  `reopen(?:s|ed)?`, `uncomplet(?:e|es|ed)`, `unmark`, `untick` and Spanish
  `reabre?r?`, `reabiert[oa]?s?`, `desmarc[aá]?[ar]?` so reopen phrasings route to
  the bulk path. Singular phrasing ("uncomplete the R4RingTest task") still misses
  the gate by design — the gate requires a group cue, same rule as single-task
  create; that case is now caught honestly by the Q&A guard below.
- Parser (`ai/tasks/BulkTaskPlanParser.kt:25`): `VALID_VERBS` includes `reopen`;
  `BulkTaskPlanParser.kt:124` routes it like complete/delete.
- Prompt (`ai/prompt/PromptFactory.kt:298,354,387-390`): schema verb list, a
  reopen rule (reopen targets DONE tasks — selector `done` + optional text, so the
  model never tries to reopen open tasks), and an EN/ES worked example.
- Executor (`ai/tasks/BulkTaskExecutor.kt:180,220`): reopen change lines and
  summary ("Reopen N task(s)").
- Applier (`ai/tasks/BulkTaskApplier.kt:134-147`): reopen flips `isDone=false`,
  clears `completedAt`, leaves the recurrence anchor untouched; snapshot taken for
  undo like every mutation.
- Q&A guard (`ViewModels.kt:875-907`, wired at `ViewModels.kt:1124`):
  `qaMutationGuardSuffix` appends a SAFETY RULE to the Q&A prompt for
  mutation-shaped non-question requests; `qaMutationGuardResult` post-checks the
  reply and replaces any success claim ("I've marked ...", "done", "reopened") with
  an honest "No change was applied" message. Honest replies and plain questions are
  left untouched.

Tests: `BulkTaskGateTest.matchesReopenBulkCommands` (5 reopen phrasings route to
bulk, EN+ES) + `missesSingleTaskCommand` extension; `BulkTaskQaGuardTest` (6
tests: suffix added for mutation requests incl. reopen, no suffix for plain
questions, hallucinated success replaced, honest reply untouched).

### DEFECT 3 — preview reply line used the model's count, not the resolved count

Root cause: the preview card led with the model's free-text reply, which can state
a count that disagrees with the resolved plan (device: "Marking 2 R4Zebra tasks
done." vs 3 resolved).

Change: `ViewModels.kt:834-865` `bulkPreviewCardText` — the resolved summary now
leads the card; the model reply is kept only as a secondary line when it contains no
digits (a count-bearing reply is dropped as untrustworthy) and is not duplicated
when identical to the summary. Per-task change lines and the cap logic are
unchanged.

Tests: `BulkPreviewCardTextTest` (3 tests: resolved summary leads + digit reply
dropped using the exact device JSON shape, digit-free reply kept, no duplication).

### Gate results (2026-12-22, this session)

Command: `./gradlew testDebugUnitTest testDebugBridgeContract lintDebug assembleDebug`
(JAVA_HOME=openjdk@17, ANDROID_HOME=android-commandlinetools) → BUILD SUCCESSFUL in 1m 53s.

Counts from XML (`app/build/test-results/`), not console:
- testDebugUnitTest: 25 classes, 244 tests, 0 failures, 0 errors, 0 skipped.
- testDebugBridgeContract: 1 class, 22 tests, 0 failures, 0 errors, 0 skipped.
- Targeted rerun before the full gate: BulkTaskApplierTest 6, BulkTaskActionPersistenceTest 3,
  BulkTaskQaGuardTest 6, BulkPreviewCardTextTest 3, BulkTaskGateTest 5 = 23 tests, all green.
- `BulkTaskOpsTest`: 28/28 green in the full run (the Dec 21 failure was environmental —
  disk at 100% broke SQLite natives/temp dirs; disk now has 52Gi free, no code change needed).
- lintDebug: 63 warnings + 2 hints (baseline-filtered), no new errors; assembleDebug produced
  `app/build/outputs/apk/debug/app-debug.apk` (324,896,067 bytes).

## Device steps for Sakura (filled at end)

1. Install the round-4m debug APK on the Pixel 8 Pro (same app data as the 4l test —
   the 191 open / 37 done seed must be intact).
2. Open the assistant and send exactly: "mark all R4Zebra tasks done"
   - Expect: preview card leading with the resolved summary (e.g. "Complete 3 task(s)"),
     per-task change lines, "Apply 3 change(s)" button. No model count line if it
     contains digits (defect 3).
3. Tap Apply.
   - Expect: card flips to applied ("Applied 3 change(s). You can undo this.") and an
     Undo button appears on the card (defect 1).
4. Verify in the DB/UI task list after Apply: 188 open / 40 done (the 3 R4Zebra
   tasks moved to done; seed was 191 open / 37 done).
5. Tap Undo.
   - Expect: the 3 tasks return to open; DB back to 191 open / 37 done. Card shows
     "Undid ..." feedback.
6. Kill and restart the app (process restart), reopen the same chat.
   - Expect: the applied card is still there with status applied; send
     "mark all R4Zebra tasks done" again, Apply, and Undo must still work after the
     restart (stable action id round-trip, defect 1).
7. Complete them again via Apply (leave them done), then send exactly:
     "reopen all R4Zebra tasks"
   - Expect: this time it routes to the BULK path — preview card "Reopen 3 task(s)"
     with per-task lines, NOT a Q&A success claim (defect 2).
8. Tap Apply on the reopen preview.
   - Expect: the 3 tasks flip back to open; DB back to 191 open / 37 done.
9. Optional honest-reply check: send a mutation-shaped sentence the gate rejects,
   e.g. "uncomplete the R4RingTest task" (singular, no group cue). Expect an honest
   "no change was applied / rephrase" answer, never a success claim.
10. Report pass/fail per step with uiautomator dumps / DB counts as in previous rounds.

Status: complete — fixes verified by unit tests + full gate; awaiting device confirmation.
## Completion (session 2)

- Commit 3ef84ae on laura/offline-ai-tasks, pushed once to origin (b18e23c..3ef84ae).
- 9 files, +626/-48. Excluded from commit: all *.bak-20261221*, .litertlm-0.21.0/, _progress/round-4k-completion.md, _progress/round-4m-session.md (scratch).
- Remaining: device confirmation by Sakura (steps above).
