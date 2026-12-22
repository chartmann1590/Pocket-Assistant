# Round 4m — Undo reachability, reopen routing, preview count honesty

Status: in progress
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

## Device steps for Sakura (filled at end)