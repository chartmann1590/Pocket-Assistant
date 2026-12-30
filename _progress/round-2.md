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
- 12:10 Part 1 committed + pushed: 5 logical commits on laura/offline-ai-tasks (9834f52 head):
  077612b (recurrenceAnchor schema v4 + migration 3->4), b9a0b82 (setDone keeps recurring open,
  advances from anchor, records completedAt), a3921ca (add-task UI: DatePicker/TimePicker,
  Feb-29 policy dialog, recurrence label), d18d34e (TaskMigration3To4Test 4 tests +
  TaskCompletionBehaviorTest 11 tests), 9834f52 (this progress file).
- 12:10 Full gate re-verified: `./gradlew testDebugUnitTest --rerun-tasks` = 89 tests / 0 failures /
  0 errors / 0 skipped (from test XML); `lintDebug` = 0 errors, 68 warnings (baseline-filtered);
  `assembleDebug` + `assembleDebugAndroidTest` BUILD SUCCESSFUL.
- 12:10 Pushed laura/offline-ai-tasks to origin (8150493..9834f52).
- 12:10 CI checked: Tests run 50292460752 (head 9834f52) = completed/success;
  Build and release run 50292460640 (head 9834f52) = completed/success.
- 12:20 Progress file committed (8981612) + pushed; CI checked again:
  Tests run 50294642707 (head 8981612) = completed/success;
  Build and release run 50294642662 (head 8981612) = completed/success.
- 12:30 CI verified for 53733e0 (progress file + CI record):
  Tests run 50296553670 (head 53733e0) = completed/success;
  Build and release run 50296554246 (head 53733e0) = completed/success.
- 12:40 CI verified for ba1cb00 (final progress file):
  Tests run 50298467474 (head ba1cb00) = completed/success;
  Build and release run 50298467511 (head ba1cb00) = completed/success.
- 12:40 Part 1 DONE. Part 2 (import/export JSON/ICS/CSV) is the remaining work; see Next Steps below.

## Part 1 summary

**What changed** (5 commits, 9834f52 head):
- `app/src/main/java/com/charles/pocketassistant/data/db/TaskSchemaSql.kt`: `recurrenceAnchor` column
  in CREATE_TASKS_V4 (nullable TEXT after dueAtLocal), `CREATE_TASKS_V3` constant for migration,
  `ALTER_TASKS_V3_TO_V4` (single String), `BACKFILL_ANCHOR_V3_TO_V4` (recurring rows only).
- `app/src/main/java/com/charles/pocketassistant/data/db/entity/Entities.kt`: `TaskEntity` gains
  `recurrenceAnchor: String?` (null = anchor is dueAtLocal for pre-v4 rows; null for one-off tasks).
- `app/src/main/java/com/charles/pocketassistant/data/db/PocketAssistantDatabase.kt`: version 3 -> 4,
  `fallbackToDestructiveMigration` removed (explicit migration instead).
- `app/src/main/java/com/charles/pocketassistant/di/AppModule.kt`: `migration3To4()` uses
  `TaskSchemaSql` constants (single-statement ALTER + backfill).
- `app/src/main/java/com/charles/pocketassistant/data/repository/Repositories.kt`: `setDone` now
  calls `RecurrenceEngine.advanceAfterCompletion(recurrence, recurrenceAnchor ?: dueAtLocal,
  timeZone, completedAtMillis=now, feb29Policy)`; recurring tasks stay `isDone=false` when next != null;
  `completedAt` recorded; non-recurring unchanged. `updateRecurrence` DAO call for anchor update.
- `app/src/main/java/com/charles/pocketassistant/ui/tasks/TasksScreen.kt`: Material 3 DatePicker +
  TimePicker dialogs in add-task flow; Feb-29 policy dialog (FEB_28 / MAR_1 / SKIP) when date is
  Feb 29 + ANNUAL; recurrence label on task cards.
- `app/src/test/java/com/charles/pocketassistant/data/db/TaskMigration3To4Test.kt`: 4 tests
  (schema v3 CREATE + ALTER + backfill; anchor null for one-off; anchor = dueAtLocal for recurring;
  completedAt preserved). Plain JVM + sqlite-jdbc (no Robolectric).
- `app/src/test/java/com/charles/pocketassistant/data/repository/TaskCompletionBehaviorTest.kt`: 11 tests
  (anchor-based advance; FEB_28/MAR_1/SKIP; monthly clamping; weekly whole-weeks; completedAt recording;
  non-recurring unchanged; null-anchor fallback). Plain JVM + sqlite-jdbc.

**Proof**: 89 tests / 0 failures / 0 errors / 0 skipped (test XML); lintDebug 0 errors;
assembleDebug + assembleDebugAndroidTest BUILD SUCCESSFUL; CI runs 50292460752 + 50292460640 success.

## Next steps — Part 2

**Format contract** (planned, not yet implemented):
- **JSON** (native, lossless): kotlinx-serialization-json; all TaskEntity fields including
  `recurrenceAnchor`, `feb29Policy`, `dueAtLocal` (ISO local string), `timeZone`; top-level
  `format`/`version`/`exportedAt`/`taskCount`; import maps `FEB_28_IN_NON_LEAP` -> `FEB_28`.
- **ICS** (VTODO + RRULE/TZID): `BEGIN:VTODO` / `DTSTAMP` / `DUE;TZID=...` / `RRULE:FREQ=...` /
  `X-RECURRENCE-ANCHOR` (custom property for anchor) / `X-FEB29-POLICY`; import parses VTODO +
  RRULE; ICS is lossy for `completedAt` and `updatedAt` (not in spec).
- **CSV** (RFC 4180): header row with all fields; fields quoted when containing comma/quote/newline;
  all 222 dataset tasks have newlines+quotes in `details` — escaping matters.

**Implementation plan**:
1. Copy `/tmp/tasks-222.json` to `app/src/test/resources/` for import tests.
2. `TaskDao`: add `getAll()` (or `observeAll()` flow) for export; existing `upsert` for import writes
   (no bulk insert in current DAO; wrap in transaction).
3. New module `app/src/main/java/com/charles/pocketassistant/data/port/` (or `importexport/`):
   - `TaskJsonImporter` / `TaskJsonExporter` (kotlinx-serialization).
   - `TaskIcsImporter` / `TaskIcsExporter` (manual VTODO parse/emit; RRULE + TZID mapping).
   - `TaskCsvImporter` / `TaskCsvExporter` (RFC 4180 quoting/escaping).
   - Each exporter takes `List<TaskEntity>`; each importer takes `InputStream` / `String` and
     returns `List<TaskEntity>` (or writes via `TaskRepository`).
4. SAF UI: `OpenDocument` for import, `CreateDocument` for export; no storage permission.
5. Reminder scheduling: imported tasks with future `dueAtLocal` -> `ReminderScheduler.schedule()`.
6. Tests: round-trip (export -> import -> identical entities) for all 3 formats; malformed-input
   tests (truncated JSON, missing fields, invalid RRULE, CSV with unescaped quotes).
7. Full gate re-run; commit Part 2 in logical commits; update `_progress/round-2.md`; push; CI check.

**Sakura device steps** (after Part 2 lands):
- Export a small task set as JSON/ICS/CSV from the app.
- Re-import each format; verify tasks reappear with correct recurrence, anchor, and Feb-29 policy.
- Verify reminders fire for imported tasks with future due dates.
- Verify CSV with newlines/quotes in `details` survives round-trip.