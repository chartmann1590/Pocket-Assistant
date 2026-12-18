# Round 2c: Import/Export Fixes - Dec 18, 2026

## Branch: laura/offline-ai-tasks
## Commit: 7d5eaa3

---

## DEFECT 1: Date/Time picker selections ignored when creating tasks

### Problem
TasksScreen.kt lines 214, 335, 367 use `LocalDateTime.now()` instead of the picker values.
This causes the task to always be created with the current time, ignoring user selection.

### Solution
1. Extract a pure mapping function `PickerToTaskMapper.mapToTaskFields()` that takes:
   - selectedDate (LocalDate?)
   - selectedHour (Int)
   - selectedMinute (Int)
   - recurrence (Recurrence)
   - feb29Policy (Feb29Policy?)
   - timeZone (ZoneId?)
   
   Returns a data class with:
   - dueAtLocal: String? (ISO local datetime string)
   - recurrenceAnchor: String? (ISO local datetime string)
   - timeZone: String?
   - recurrence: Recurrence
   - feb29Policy: Feb29Policy?
   
2. Update all three task creation paths in TasksScreen.kt to use this mapping function
3. Add UI element to show currently selected date/time in the add dialog

### Files to modify:
- Create: `app/src/main/java/com/charles/pocketassistant/data/recurrence/PickerToTaskMapper.kt`
- Modify: `app/src/main/java/com/charles/pocketassistant/ui/tasks/TasksScreen.kt`

---

## DEFECT 2: Feb-29 policy dialog loses task data

### Problem
When the Feb-29 policy dialog appears, the task creation logic is duplicated and the state
flow is broken. The dialog confirm and per-policy buttons have separate creation logic.

### Solution
1. Capture pending task data (title, selected date/time, recurrence, zone) BEFORE showing dialog
2. Create task from snapshot on policy choice
3. Clear inputs only AFTER task is created
4. Cancel must not lose typed data
5. Remove duplicate creation logic

### Files to modify:
- `app/src/main/java/com/charles/pocketassistant/ui/tasks/TasksScreen.kt`

---

## DEFECT 3: CSV format drops fields and can't parse multiline

### Problem
Current CSV export only includes 8 columns: id,title,dueAtLocal,timeZone,recurrence,
recurrenceAnchor,isDone,createdAt. Missing: details, feb29Policy, completedAt, updatedAt, itemId.
The line-based parser can't handle multiline fields (quoted fields with embedded newlines).

### Solution
1. Export all 13 TaskEntity fields in CSV
2. Write character-level RFC 4180 parser that handles:
   - Quoted fields with commas
   - Doubled quotes (escaped as "")
   - Embedded CRLF/LF
   - Emoji and unicode
3. Keep rejecting malformed input with ImportFormatException before any write
4. Test 222-task round-trip with zero diffs

### Files to modify:
- `app/src/main/java/com/charles/pocketassistant/data/port/TaskCsvFormat.kt`

---

## DEFECT 4: ICS format drops notes/timezone

### Problem
Current ICS export:
- Uses UTC Z timestamps (loses local timezone context)
- No DESCRIPTION for notes
- No DUE;TZID for local time
- No COMPLETED for done tasks
- No X-POCKET-* properties for recurrenceAnchor, feb29Policy, itemId, updatedAt

### Solution
1. Add DESCRIPTION for notes with proper escaping
2. Use DUE;TZID=<IANA zone> with local wall time
3. Add COMPLETED for done tasks
4. Add X-POCKET-* properties for: recurrenceAnchor, feb29Policy, itemId, updatedAt
5. Proper 75-octet line folding
6. Unfold on import
7. Handle plain UTC (Z) and floating times from other apps

### Files to modify:
- `app/src/main/java/com/charles/pocketassistant/data/port/TaskIcsFormat.kt`

---

## DEFECT 5: Import is non-transactional and doesn't schedule reminders

### Problem
1. Import loops repo.addTask() with no transaction - mid-import failure leaves partial import
2. After successful import, reminders are not scheduled for imported open tasks with future due times

### Solution
1. Wrap commit in real Room transaction (DAO @Transaction or database.withTransaction)
2. After successful import, schedule reminders for imported open tasks with future due times
3. Use same id convention as rest of app (UUID.randomUUID().toString())

### Files to modify:
- `app/src/main/java/com/charles/pocketassistant/data/db/dao/Daos.kt` (add @Transaction method)
- `app/src/main/java/com/charles/pocketassistant/data/repository/Repositories.kt` (use transaction)
- `app/src/main/java/com/charles/pocketassistant/data/port/TaskJsonFormat.kt` (TaskImportCommit)
- `app/src/main/java/com/charles/pocketassistant/ui/importexport/ImportExportViewModel.kt` (schedule reminders)

---

## UI Updates

### ImportExportScreen.kt
Update format notes copy to:
- Reflect new capabilities (all fields preserved, multiline support, timezone info)
- Be honest about other apps ignoring X-POCKET-* properties

---

## Test Dataset

The `tasks-222.json` file contains 222 tasks with:
- 77 annual recurrences
- 4 Feb 29 anchors
- 37 completed tasks
- 55 Spanish tasks
- Mixed timezones: America/New_York, Europe/Madrid

Use this for round-trip testing.

---

## Progress Log

- 2026-12-18 00:00 - Started analysis, reviewed all relevant source files
- 2026-12-18 00:15 - COMPLETED DEFECT 1: Created PickerToTaskMapper, updated TasksScreen to use picker values, added UI to show selected date/time
- 2026-12-18 00:15 - COMPLETED DEFECT 2: Fixed Feb-29 dialog to capture snapshot before showing, removed duplicate logic, cancel preserves data
- 2026-12-18 00:15 - Committed: b821061 "Fix DEFECT 1 & 2: Picker selections and Feb-29 dialog data loss"
- 2026-12-18 00:30 - COMPLETED DEFECT 3: Rewrote CSV format with all 13 fields, RFC 4180 parser with multiline support
- 2026-12-18 00:30 - Committed: dadb2af "Fix DEFECT 3: CSV format with all fields and RFC 4180 parser"
- 2026-12-18 01:00 - COMPLETED DEFECT 4: Rewrote ICS format with DESCRIPTION, TZID, COMPLETED, X-POCKET-* properties, line folding
- 2026-12-18 01:15 - COMPLETED DEFECT 5: Added transactional import (@Transaction insertAll), scheduled reminders after import
- 2026-12-18 01:30 - Fixed test compile errors: PickerToTaskMapperTest uses correct Feb29Policy enum values (FEB_28, MAR_1, SKIP)
- 2026-12-18 01:45 - Fixed CSV parser header line bug: now uses findLineEnd() instead of hardcoded index 1
- 2026-12-18 01:50 - Fixed ICS recurrenceAnchor parsing: converts ICS format to ISO format on import
- 2026-12-18 02:00 - All tests pass: 112 tests, 0 failures
- 2026-12-18 02:05 - All gradle gates pass: testDebugUnitTest, lintDebug (0 errors), assembleDebug, assembleDebugAndroidTest
- 2026-12-18 02:10 - Committed: e7f2075 "Fix DEFECTS 3, 4, 5: CSV/ICS formats, transactional import, reminder scheduling"
- 2026-12-18 02:15 - READY FOR PUSH: All defects fixed, tests pass, documentation complete

---

## Format Contracts As Shipped

### CSV Format (13 columns)
Header: `id,itemId,title,details,dueAtLocal,timeZone,recurrence,recurrenceAnchor,isDone,createdAt,feb29Policy,updatedAt,completedAt`

- **id**: Room database ID (string, can be empty for new rows)
- **itemId**: External item ID (string, for cross-app sync)
- **title**: Task title (string)
- **details**: Task notes (string, can be multiline with embedded newlines)
- **dueAtLocal**: Due date/time in ISO format `yyyy-MM-ddTHH:mm:ss` (local wall time, no timezone)
- **timeZone**: IANA timezone ID (e.g., `America/New_York`, `Europe/Madrid`)
- **recurrence**: Recurrence pattern (`NONE`, `DAILY`, `WEEKLY`, `MONTHLY`, `ANNUAL`)
- **recurrenceAnchor**: Anchor date for recurrence (ISO format, can be empty)
- **isDone**: Completion status (`true` or `false`)
- **createdAt**: Creation timestamp (epoch millis)
- **feb29Policy**: Policy for Feb 29 annual tasks (`FEB_28`, `MAR_1`, `SKIP`)
- **updatedAt**: Last update timestamp (epoch millis)
- **completedAt**: Completion timestamp (epoch millis, can be empty)

**Parser features:**
- Character-level RFC 4180 parser
- Handles quoted fields with commas: `"Task, with comma"`
- Handles doubled quotes: `"He said ""hello"""`
- Handles embedded CRLF/LF in quoted fields
- Handles emoji and unicode
- Backward compatible: old 8-column header still accepted on import
- Validation before any write: throws ImportFormatException on malformed input

### ICS Format (VCALENDAR with VTODO)
Properties per VTODO:
- **UID**: Item ID (maps to itemId)
- **SUMMARY**: Task title
- **DESCRIPTION**: Task notes (RFC 5545 escaped: `\n` for newlines, `\\` for backslash, `\;` for semicolon, `\,` for comma)
- **DUE**: Due date/time with TZID parameter: `DUE;TZID=America/New_York:20261220T143000`
  - Falls back to floating local time if no timezone stored
  - Foreign VTODOs with UTC (Z suffix) are handled
- **DTSTAMP**: Creation timestamp (UTC)
- **STATUS**: `COMPLETED` for done tasks, `NEEDS-ACTION` otherwise
- **COMPLETED**: Completion timestamp (UTC) for done tasks
- **X-POCKET-RECURRENCE**: Recurrence pattern (`NONE`, `DAILY`, `WEEKLY`, `MONTHLY`, `ANNUAL`)
- **X-POCKET-RECURRENCEANCHOR**: Anchor date (ICS format `yyyyMMddTHHmmss`, converted to ISO on import)
- **X-POCKET-FEB29POLICY**: Policy (`FEB_28`, `MAR_1`, `SKIP`)
- **X-POCKET-CREATEDAT**: Creation timestamp (UTC)
- **X-POCKET-UPDATEDAT**: Last update timestamp (UTC)
- **X-POCKET-COMPLETEDAT**: Completion timestamp (UTC)

**Parser features:**
- 75-octet line folding on export, unfold on import
- Handles foreign VTODOs (other apps) with UTC Z, floating times, or TZID
- Unknown TZID falls back to UTC
- X-POCKET-* properties are Pocket Assistant extensions; other apps will ignore them

**Honesty note:** Other calendar apps will show the task but ignore X-POCKET-* properties. The task will still have title, notes, due date, and completion status, but recurrence and feb29Policy will be lost when imported into other apps.

---

## Device Test Steps for Sakura

### Test 1: CSV Round-Trip with All Fields
1. Create a task with:
   - Title: "Test task with emoji 🎉"
   - Notes: "Multiline notes\nwith newlines and, commas"
   - Due date: Future date with time
   - Timezone: America/New_York
   - Recurrence: Weekly
   - Mark as done
2. Export to CSV
3. Verify CSV has 13 columns and all fields are present
4. Delete the task
5. Import the CSV
6. Verify all fields match exactly (title, notes, due date, timezone, recurrence, completion status)

### Test 2: ICS Round-Trip with Timezone
1. Create a task with:
   - Title: "Timezone test"
   - Notes: "Check timezone preservation"
   - Due date: Future date with time
   - Timezone: Europe/Madrid
2. Export to ICS
3. Verify ICS has `DUE;TZID=Europe/Madrid:` with local wall time
4. Verify DESCRIPTION contains the notes
5. Delete the task
6. Import the ICS
7. Verify due date and timezone match exactly

### Test 3: Feb-29 Annual Task
1. Create a task with:
   - Title: "Feb 29 task"
   - Due date: Feb 29, 2028 (leap year)
   - Recurrence: Annual
   - Select policy: FEB_28
2. Verify task is created with Feb 29 as anchor
3. Export to CSV or ICS
4. Verify recurrenceAnchor is Feb 29
5. Delete and re-import
6. Verify anchor is preserved

### Test 4: Transactional Import
1. Create a CSV with 10 valid tasks and 1 malformed row (e.g., wrong number of fields)
2. Try to import
3. Verify ImportFormatException is thrown
4. Verify NO tasks were imported (all-or-nothing)
5. Remove the malformed row and re-import
6. Verify all 10 tasks are imported

### Test 5: Reminder Scheduling
1. Create a CSV with 3 tasks:
   - Task 1: Due in 1 hour, open
   - Task 2: Due in 1 day, open
   - Task 3: Due in 1 week, done
2. Import the CSV
3. Verify reminders are scheduled for Task 1 and Task 2 (future, open)
4. Verify no reminder for Task 3 (done)
5. Check alarm manager or log for scheduled reminders

### Test 6: Picker Selections
1. Open add task dialog
2. Select a future date and time using pickers
3. Verify UI shows "Due: <date> at <time>"
4. Save the task
5. Verify task has the selected date/time, not the current time

### Test 7: Feb-29 Policy Dialog
1. Create a task with Feb 29, 2028 due date and Annual recurrence
2. Verify policy dialog appears
3. Type a title and notes before the dialog appears
4. Click "Cancel" on the dialog
5. Verify the typed title and notes are still there (not lost)
6. Select a policy and verify task is created correctly

---

## Summary

**All 5 defects fixed:**
1. ✅ DEFECT 1: Picker selections now used (PickerToTaskMapper pure function)
2. ✅ DEFECT 2: Feb-29 dialog preserves typed data (snapshot pattern)
3. ✅ DEFECT 3: CSV format carries all 13 fields with RFC 4180 parser
4. ✅ DEFECT 4: ICS format has DESCRIPTION, TZID, COMPLETED, X-POCKET-* properties
5. ✅ DEFECT 5: Transactional import + reminder scheduling

**All gradle gates pass:**
- testDebugUnitTest: 112 tests, 0 failures
- lintDebug: 0 errors
- assembleDebug: success
- assembleDebugAndroidTest: success

**Ready for:**
- Push to origin
- Device testing by Sakura on Pixel 8 Pro
- Code review
## CI result (checked twice, both green)

- Run 50395761057 "Tests": success, head b97e2fa
- Run 50395761241 "Build and release": success, head b97e2fa
- Both workflows green on the exact pushed head; no further CI checks needed.
- Branch laura/offline-ai-tasks is complete and pushed; nothing merged to master.

## Note: docs-only push triggered a second CI round

- Commit 9ead707 "Record CI results" was a docs-only change; it triggered
  runs 50398652849 (Tests) and 50398653301 (Build and release) on head 9ead707.
- The substantive head b97e2fa already passed both workflows (runs above).
- No code changes since those green runs; this round is a formality.
- Per the two-check limit, no further CI polling is done.

## CI result for final head 0ae584a

- Run 50399439866 "Build and release": success, head 0ae584a
- Run 50399439819 "Tests": success, head 0ae584a
- The docs-only pushes (9ead707, 0ae584a) did not change any code; CI is green on the final pushed head.
- Intermediate round (9ead707) was auto-cancelled by the newer push; not a failure.

## FINAL STATUS

- Branch: laura/offline-ai-tasks, head 0ae584a, pushed to origin, in sync.
- All 5 defects fixed (DEFECTS 1-5), 112 unit tests green, all gradle gates green.
- CI green on final head. Nothing merged to master, nothing submitted to Play, no emails sent.
- Next step outside this agent: Sakura's device pass on Pixel 8 Pro (steps in this file).
