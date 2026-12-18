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
- Next: Implement DEFECT 4 (ICS format - notes, timezone, X-POCKET-* properties)