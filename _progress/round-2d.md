# Round 2d — defect fixes (laura/offline-ai-tasks)

Status: COMPLETE. All 5 defects fixed, 22 tests in TaskImportExportTest (121 total), 0 lint errors.

## Defects fixed

### Defect 1: NONE tasks lose picked date/time
- TasksScreen: "Due:" label shown whenever `newTask.isNotBlank()` (was hidden when repeat=NONE)
- ViewModels `addManualTask`: accepts optional `dueAtLocal: String?` and `timeZone: String?`; NONE path persists dueAtLocal/timeZone/dueAt via `RecurrenceEngine.localStringToMillis`
- TasksScreen NONE add branches pass dueAtLocal/timeZone to `addManualTask`

### Defect 2: ICS export drops recurrence rule; import ignores RRULE
- TaskIcsFormat export: `rruleFor()` writes real RRULE (FREQ=DAILY/WEEKLY/MONTHLY/YEARLY, INTERVAL=1 only; BYMONTH=2;BYMONTHDAY=29 for Feb-29 annuals) alongside X-POCKET-RECURRENCE
- TaskIcsFormat import: `recurrenceFromRrule()` maps RRULE to Recurrence when X-POCKET-RECURRENCE absent; accepts only FREQ=YEARLY with BYMONTH=2;BYMONTHDAY=29 as the Feb-29 anchor; rejects INTERVAL>1, COUNT/UNTIL, other BY* with ImportFormatException
- TaskImportCommit returns `CommitOutcome` (plain data class, not ImportResult subclass — kapt fix)

### Defect 3: ICS dueAt computed in device zone instead of task zone
- TaskIcsFormat parse: `taskZone = resolveZone(props["DUE_TZID"] ?: deviceZone.id)`; `dueAt = dueLocal?.atZone(taskZone)?.toInstant()?.toEpochMilli()`

### Defect 4: ICS SUMMARY not unescaped on import
- TaskIcsFormat parse: `unescape()` applied to SUMMARY and DESCRIPTION; round-trip preserves punctuation

### Defect 5: Imported reminder IDs random; pre-commit entities used
- TaskJsonFormat `TaskImportCommit.commit()` returns `CommitOutcome` with `committed: List<TaskEntity>` (re-read from DB after insert)
- ViewModels `importedReminderId` companion: deterministic `UUID.nameUUIDFromBytes("import:${taskId}:${kind}")`
- ImportExportScreen: three import launchers pass `result.committed` to `scheduleRemindersForImported`

### Honesty extras
- X-POCKET-CREATEDAT/UPDATEDAT: millis precision via `utcStampMillis()` (SSS suffix); parse handles millis via `parseIcsUtcMillis()`
- DTSTAMP: `Instant.now()` in UTC (RFC 5545 required)

## Tests
- 22 tests in TaskImportExportTest (was 13; +9 round-2d)
- 121 total unit tests, 0 failures
- 0 lint errors

## Gates
- testDebugUnitTest: BUILD SUCCESSFUL
- lintDebug: BUILD SUCCESSFUL, 0 errors
- assembleDebug: BUILD SUCCESSFUL
- assembleDebugAndroidTest: BUILD SUCCESSFUL

## Device procedures for Sakura
### One-off task with selected date
1. Open Pocket Assistant, tap "+" to add a task
2. Enter a title, set recurrence to "None" (one-off)
3. Tap the "Due:" field and pick a date/time (e.g. tomorrow at 09:00)
4. Save the task
5. Verify the task appears in the list with the correct due date
6. Reopen the task — the date/time should still be correct

### Foreign ICS import with annual RRULE
1. Create an .ics file with a VTODO that has:
   - `RRULE:FREQ=YEARLY` (no X-POCKET-RECURRENCE)
   - `DUE;TZID=Europe/Madrid:20280229T100000`
   - `SUMMARY:Test annual task`
2. Import the .ics file in Pocket Assistant
3. Verify the task imports with recurrence=ANNUAL, timeZone=Europe/Madrid
4. Verify the due date is 2028-02-29T10:00:00 in Europe/Madrid (not device zone)

## Log
- 16:47 restart; gates green on clean tree
- 17:00 all 5 defect fixes written across 6 files
- 17:10 kapt compile fix: CommitOutcome as plain data class
- 17:20 RRULE import fix: Feb-29 BYMONTH/BYMONTHDAY acceptance
- 17:30 test fixes: UID substring + millis parser
- 17:35 all gates green, 121 tests, 0 lint errors
- 17:40 commits made, pushing