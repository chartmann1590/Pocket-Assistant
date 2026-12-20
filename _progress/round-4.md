# Round 4 Progress — Bulk Local-AI Task Operations + Round-3c Leftovers

Branch: `laura/offline-ai-tasks` only. Head at start: 0aabd09 (round-3c CI green).
Rules: never merge/master/Play/Console/email. AdMob stays. Local AI never wired to ads.
English only. Text-only (no images). Verify before claiming done.

## PLAN (written first, updated as work proceeds)

### Part 0 — Round-3c leftovers (do FIRST)
- [ ] 0.1 Onboarding skip: add honest "Skip for now — set up AI later" path that
      completes onboarding with zero AI setup (no model, no Ollama). AI screens must
      show a clear "set up AI" state with path to settings, never crash/spin/silent fail.
      Laura must be able to import 222 tasks + get alarms without any model.
- [ ] 0.2 Dismiss semantics: CODE is right (AlarmActionReceiver dismiss clears snooze
      marker only; AlarmReceiver re-arms next occurrence). But AlarmSyncTest.kt line 35
      header + test at ~172-190 says "dismissing an alarm cancels it and does not re-arm"
      (test actually calls repository.setDone(taskId,true) — wrong contract). Fix test to
      assert real contract: dismissed recurring → still open, next occurrence armed;
      dismissed one-shot → still open, no alarm. Fix _progress/round-3c.md lines 134, 155, 170.
      Do NOT change alarm behavior.

### Part 1 — Grounded bulk task-op engine (pure, tested, no UI)
- [ ] 1.1 Plan model + parser: ops with verb (list/create/edit/reschedule/complete/delete)
      + selector + change. NEVER trust hallucinated IDs — model never invents task IDs.
- [ ] 1.2 Selectors evaluated against Room: status (open/done), due window (overdue/today/
      this week/date range/no date), text contains (title/notes, case+accent insensitive),
      recurrence (annual/any/none).
- [ ] 1.3 Candidate prefilter: deterministic keyword/date prefilter, capped list with
      indices T1..T40 + title/due/recurrence; only that list goes in prompt; model selects
      indices; unoffered index = parse failure.
- [ ] 1.4 Dates: prompt carries today's date/timezone/weekday; model returns explicit ISO
      local date-times, never "tomorrow". Reschedule: "move to <dt>" + "shift by N
      days/weeks" (preserve time-of-day, timezone, recurrence anchor semantics — must NOT
      erode recurrenceAnchor like round-1 bug).
- [ ] 1.5 Create: many tasks from one instruction (recurrence/notes/exact times/timezone).
- [ ] 1.6 Complete goes through SAME repository path UI uses (setDone → recurring advance,
      alarm re-sync). All mutations re-sync alarms via AlarmScheduler.sync. No second
      scheduling owner, no direct DAO writes skipping invariants.
- [ ] 1.7 Parse/validation failures change NOTHING, surface honestly. All-or-nothing default
      for mixed valid/invalid plans.
- [ ] 1.8 Preview/confirmation/undo non-negotiable: mutations NEVER auto-execute. Preview
      lists real titles with before→after + counts. User confirm/cancel. Apply transactional
      where Room allows. Undo snapshot (full prior rows for edit/delete/complete, IDs for
      created) restoring exact prior state incl. alarms. Undo survives ≥ chat session
      (persist last op). Second op must not silently corrupt first's undo (stack or state plainly).

### Part 2 — Wire into assistant
- [ ] 2.1 Route task-op instructions through engine for LocalLlmEngine first. Keep Ollama/
      Nano on same plan format if cheap, else document. Ordinary Q&A unchanged — a question
      must not become a mutation.
- [ ] 2.2 "List" answers rendered from DB by app (model may shape selector only).
- [ ] 2.3 Prompt: few-shot examples all six verbs, bulk filters, index selection, shifts,
      note-append, English AND Spanish. Small enough for smallest local model tier. State
      prompt size in this file.
- [ ] 2.4 UI: preview/confirm/undo in assistant conversation, honest progress/errors.
      New strings in resources (no hardcoded Text).

### Tests
- [ ] Pure engine with recorded sloppy model outputs (JSON in fences, trailing prose,
      missing fields, invented indices, empty selectors, impossible dates, mixed
      valid/invalid plan — all-or-nothing).
- [ ] Resolution vs seeded DB at Laura's scale (tasks-222.json): overdue filter, accent-
      insensitive Spanish titles, annual-only, date windows across DST America/New_York +
      Europe/Madrid.
- [ ] apply/undo: bulk delete+undo restores field-for-field; bulk complete of recurring
      advances each; shift-by-week preserves times/anchors; note-append preserves notes;
      alarms re-synced via Robolectric shadow.
- [ ] Onboarding-skip test.
- [ ] Existing tests stay green (168 at round-3c close); counts from XML.

### DONE criteria
- [ ] `./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest` green
- [ ] XML counts recorded, 0 lint errors
- [ ] Pushed ONCE at end, CI checked at most twice (sleep-then-check, no loop)
- [ ] No CI-status commits
- [ ] This file describes only what code does: plan format, selector semantics,
      recurring-reschedule semantics, undo scope, prompt size, wired backends, exact device
      script for Sakura (model tier, sample instructions per verb EN+ES, preview/undo
      expectations, log tags from real Log calls).
- [ ] NOT started: Spanish UI (round 5), billing.

## LOG

### 2026-12-19 session start
- Verified: branch laura/offline-ai-tasks, head 0aabd09, clean tree.
- Next: explore key files (grep-only for big ones), then implement Part 0.
### 2026-12-20 06:50 — Part 1 engine fixes committed (4de0780)
- BulkTaskOpsTest: 16/16 green (was 15/16).
- Full suite: 185 tests / 18 classes, 0 failures, 0 errors, 0 skipped.
- Fixes: matchesDueWindow nowMillis bug, ReschedulePlanner seconds + moveTo time-of-day preservation, seedDb feb29Policy default, BulkTaskExecutor.ResolvedPlan.nowMillis, BulkTaskApplier.applyComplete deterministic recurring-complete path, RecurrenceEngine.parseLocal date-only string support.
- Next: Part 2 wiring (AssistantViewModel.send() route through engine, preview/confirm/undo UI, prompt few-shot EN+ES, resource strings).
