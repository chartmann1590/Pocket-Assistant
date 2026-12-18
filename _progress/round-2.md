# Round 2 — Anchor-bug fixes + import/export (JSON, ICS, CSV)

Date: 2026-12-18. Branch: `laura/offline-ai-tasks` (head 8150493). Agent: Qwen (text-only).
Brief: docs/BRIEF-laura.md. Tester: Sakura (real Pixel 8 Pro).

## Plan

### Part 1 — Round-1 bug fixes (before any Part 2 work)
1. Anchor mutation bug: `TaskRepository.setDone` overwrote `dueAtLocal` via `updateRecurringDueAt`,
   destroying the anchor (annual 2028-02-29 FEB_28 became permanently Feb 28; monthly Jan 31 drifted).
   Fix: new `recurrenceAnchor` column (full ISO local date-time with seconds); migration 3->4 backfills
   anchor = dueAtLocal for recurring rows; `dueAtLocal` becomes the current occurrence; engine computes
   from the anchor. Migration test on shared schema SQL with sqlite-jdbc.
2. Completing a recurring task buried it (isDone=true + advanced date = never reappears in Upcoming).
   Fix: completing a recurring task advances to the next occurrence and stays OPEN (isDone=false);
   `completedAt` records last completion. Only stays done if no next occurrence exists.
3. Add-task UI can't pick a date. Fix: Material 3 DatePicker/TimePicker in the add flow, Feb-29 policy
   choice when date is Feb 29 + ANNUAL, recurrence displayed on task rows.

### Part 2 — Import/export (only after Part 1 green)
- Formats: native JSON (lossless), ICS (VTODO + RRULE/TZID), CSV (RFC 4180), all importable back.
- Dataset: /tmp/tasks-222.json (222 tasks; 77 annual; 4 on Feb-29-2028 with explicit policy;
  37 done; 55 Spanish; America/New_York + Europe/Madrid).
- UI via Storage Access Framework (CreateDocument/OpenDocument), no storage permission.
- Reminder scheduling for imported tasks via existing ReminderScheduler path.

## Log

- 03:59 round-2.md created; branch verified at 8150493 clean; dataset re-verified (222 tasks,
  format pocket-assistant-tasks v1, 106 date-only anchors, 4 Feb-29 ANNUAL with
  feb29Policy=FEB_28_IN_NON_LEAP, 37 done, zones 111/111 NY/Madrid).
- ~04:20 Part 1 implemented: recurrenceAnchor column (v4), migration 3->4 (ALTER + backfill),
  setDone keeps recurring tasks open + advances from anchor, add-task UI date/time pickers +
  Feb-29 policy dialog + recurrence label. compileDebugKotlin green.
- ~04:30 Tests: TaskMigration3To4Test (4) + TaskCompletionBehaviorTest (11) green. Fixed test-design
  bugs (NULL-anchor drift on inserted rows; sqlite-jdbc placeholder miscount on NULL literals;
  Long-vs-Integer assertEquals). Full gate green: 89 tests / 0 failures / 0 errors / 0 skipped,
  lintDebug 0 errors (68 warnings, baseline-filtered), assembleDebug + assembleDebugAndroidTest OK.
- ~04:40 Part 1 committed in 4 logical commits on laura/offline-ai-tasks: 077612b (schema/migration),
  b9a0b82 (setDone semantics), a3921ca (UI), d18d34e (tests). Part 2 next.