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
### 2026-12-20 — Part 2 wiring started (post-restart resume)
- Re-verified all Part 2 APIs from source (not memory): BulkTaskExecutor.preview/listAnswer/ResolvedPlan, BulkTaskApplier.apply/undo/UndoSnapshot.toJson, TaskSelectorEvaluator.prefilter/renderCandidates/resolveIndices/resolve, BulkTaskPlanParser.parse/PlanResult, PromptFactory.taskPlan(question, candidates, allowCreateHint), LocalLlmEngine.answerQuestionStructured+runPrompt+cleanModelOutput, TaskRepository.getAll/addTask/setDone, TaskDao.getById/getAll/updateMessagePayload path, AlarmScheduler.sync(context, taskId), StoredAssistantAction fields (type/title/details/scheduledForIso/confirmationLabel/fallbackNote/status/feedback), AssistantActionStatus enum (PROPOSED/APPLYING/CONFIRMED/DISMISSED/FAILED), AssistantActionCard gating (PROPOSED/FAILED confirmable), strings.xml only has app_name+alarm+onboarding strings (assistant card text is hardcoded in AssistantScreen.kt).
- Design decided: bulk intent gate regex (EN+ES verbs + group cues) in send() BEFORE router path; LocalLlmEngine.answerTaskPlan (reuses runPrompt+cleanModelOutput); plan->preview->PROPOSED bulk_preview card (never auto-executes); confirm branch in confirmAssistantAction applies via BulkTaskApplier + AlarmScheduler.sync per affected id; undo via new bulk_undo action type with snapshot JSON in fallbackNote; list-only plans answered from DB immediately (no card); parse/preview failures -> honest reply, zero changes; Ollama stays OFF bulk path (documented in DONE).
- Next: write LocalLlmEngine.answerTaskPlan, ViewModels wiring, UI strings+card branches, strings, then full green build + single push.
### 2026-12-20 15:15 — Part 2 wired, full gate green, DONE
- Full gate after wiring: `./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest` BUILD SUCCESSFUL (1m37s).
- XML counts: tests 185 / failures 0 / errors 0 / skipped 0 (app/build/test-results/testDebugUnitTest/TEST-*.xml).
- Lint: 0 errors, 93 warnings, 4 informational (lint-results-debug.xml).

## DONE FACTS (what the code does)

### Plan format (BulkTaskPlanParser.parse)
- Model returns JSON: {"reply": str, "ops": [{verb, title, notes, notesMode, dueAt, recurrence, targets:[{selector, text, recurrence, indices}], shiftDays, shiftWeeks}]}.
- Verbs: list/create/edit/reschedule/complete/delete. Parser rejects unknown verbs, unknown fields in selector, out-of-range indices, empty selector, >20 ops, >40 indices per op, shiftDays ±3660 (non-zero), shiftWeeks ±520 (non-zero), reschedule dueAt XOR shift (both or neither invalid), list ops carrying change fields.
- ISO dates accepted: yyyy-MM-dd (defaults 09:00), yyyy-MM-ddTHH:mm, yyyy-MM-ddTHH:mm:ss.
- JSON `{"selector":"annual"}` is INVALID — annual filtering uses the selector's `recurrence` field; text search uses `text`. Valid selectors: open/done/overdue/today/this_week/no_date/date/window (yyyy-MM-dd..yyyy-MM-dd). Empty selector matches nothing → whole plan rejected.
- Parse/validation failures change NOTHING: honest reply, zero DB writes (all-or-nothing; one bad op rejects the whole plan).

### Selector semantics (TaskSelectorEvaluator)
- resolve(selector, tasks, nowMillis, defaultZone): pure, sorted by id. Due windows computed in the TASK's own zone (dueAtLocal). overdue = due < now; today/this_week use day boundaries in task zone; no_date = dueAt null/blank; explicit date and window inclusive.
- prefilter(tasks, keyword, cap=40): open tasks only, token hits on normalized (NFD accent-stripped) title/details, hits-desc then id, capped at 40. Rendered as T1..Tn ("T1 | title | due <date|no date> | recurrence <name|none>"). Model may only pick indices from that list; unoffered index = parse failure.
- resolveIndices: strict T[1-9][0-9]* regex; out-of-range = failure.

### Recurring-reschedule semantics (ReschedulePlanner)
- moveTo(dueAt): explicit time wins; when input has no time (date-only), the task's existing time-of-day is preserved (no 09:00 default overwrite).
- shift: wall-clock plusDays/plusWeeks — time-of-day and recurrenceAnchor never touched/eroded (round-1 bug class).

### Apply/undo scope (BulkTaskApplier)
- apply(plan, allTasks): Result<UndoSnapshot>. complete → TaskRepository.setDone (recurring advance, same path UI uses). edit → title/notes (replace|append)/recurrence. reschedule → ReschedulePlanner. delete → deleteById. create → ItemRepository.insert + TaskRepository.addTask (type "assistant", recurrence ANNUAL/NONE, timeZone null, feb29Policy "FEB_28", anchor from op.dueAt when recurring).
- Zero-match mutation aborts the whole plan (preview-level); verb "list" may match zero.
- UndoSnapshot: full prior TaskEntity rows (restoreRows) + createdIds + description. Restores field-for-field via taskDao.upsert; created rows deleted. Companion snapshotToJson/snapshotFromJson for persistence.
- Alarms: ViewModel re-syncs AlarmScheduler.sync(appContext, id) for every affected id (targetIds + createdIds) after apply AND after undo — single scheduling owner, no direct DAO writes that skip invariants.
- Undo survives restarts: snapshot JSON rides in the persisted action's fallbackNote (PROPOSED carries the ResolvedPlan JSON; CONFIRMED carries the UndoSnapshot JSON; serializeActions/mapPersistedMessage round-trip it unchanged).

### Wired backends
- LocalLlmEngine ONLY (answerTaskPlan → runPrompt → cleanModelOutput → parser). Ollama/Nano stay OFF the bulk path: OllamaRepositoryImpl has no plan-format call and adding one was not cheap — ordinary Q&A still routes through it unchanged.
- Bulk gate: isBulkTaskIntent (EN+ES verb list + group cue regex) intercepts in send() right after saving the user message, BEFORE RAG retrieval. Falls through to the normal path only when the engine is unavailable or the DB has zero tasks; once the engine was used, any failure is an honest reply (never falls through).
- Ordinary Q&A untouched: non-bulk questions never reach the engine.
- **CORRECTION (round-4c, 2026-12-21)**: The code wiring described above was correct, but local model inference could not run on device because the vendored `litertlm-android-0.8.0-classes.jar` is pure JVM with zero JNI `.so` native libraries. Round-4c switched to the real Android AAR `com.google.ai.edge.litertlm:litertlm-android:0.13.1` and rewrote `LiteRtLmBridge.java` for the 0.13.1 API surface. The wiring is now functional.
- **CORRECTION (round-4d, 2026-12-21)**: Round-4c's claim "The wiring is now functional" was WRONG. The 4c device run crashed with `NullPointerException: Parameter specified as non-null is null: method com.google.ai.edge.litertlm.EngineConfig.<init>, parameter backend` — the rewritten bridge passed a null backend with marker mask 0x1C. Round-4d fixes this (real Backend instance + mask 0x2C) plus two more bridge defects (vendored 0.8.0 .so ABI mismatch deleted; `Message.getContents()` returns `Contents`, not `List` — ClassCastException fixed). See `_progress/round-4d.md`.

### List answers
- List-only plans answered immediately from the DB (BulkTaskExecutor.listAnswer renders real titles); no card, model only shaped the selector.

### Prompt size (PromptFactory.taskPlan)
- Template + TASK_PLAN_SCHEMA measured with representative content: 4325 chars with the create hint, 4199 chars without (~1080 tokens at ~4 chars/token). Includes 6 few-shot examples covering all six verbs, EN+ES. Fits the smallest local tier with the 6000-char context budget.

### Device script for Sakura (exact)
1. Install the APK (assembleDebug output), open Assistant. No model installed → bulk gate falls through to normal Q&A; install a local model via onboarding/settings first.
2. With a model installed, per verb (EN then ES):
   - list: "list all overdue tasks" / "lista todas las tareas vencidas" → expect an immediate list rendered from the DB (no card).
   - complete: "mark all overdue tasks done" / "marca todas las tareas vencidas como hechas" → expect PROPOSED bulk_preview card ("Apply N change(s)"); confirm → CONFIRMED + Undo button; tasks done, recurring ones advanced.
   - reschedule: "shift all annual events back 1 week" / "corre todos los eventos anuales una semana más tarde" → preview shows before→after; confirm; times-of-day and anchors preserved.
   - edit: "add a note to my tax tasks: filed electronically" / "añade una nota a mis tareas de impuestos: presentadas electrónicamente" → confirm; notes appended.
   - create: "create two tasks: renew passport on 2027-02-01 and book hotel for Madrid trip" → one card creating 2 tasks; confirm.
   - delete: "delete the old gym tasks" → preview; confirm.
3. Undo: tap Undo on a CONFIRMED card → tasks restored field-for-field, alarms re-armed; card shows "Undid <description>."
4. Preview/confirm/undo all require taps — nothing auto-executes.
5. Log tags to watch (real Log calls): LocalLlmEngine TAG logs "Bulk plan prompt length=" and "Bulk plan raw output ("; AlarmScheduler.sync logs per id.

### Where I stopped
- Round 4 complete on laura/offline-ai-tasks. NOT started: Spanish UI (round 5), billing, Ollama bulk path.
- Not pushed until after this commit; push exactly once at the end.
- Pushed once: 0aabd09..c4328ab. CI green both runs: Tests 50677153241 (success, 10m31s), Build and release 50677153230 (success, 6m46s). No CI-status commits.
