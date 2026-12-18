# Round 2b Progress — Import/Export (JSON, ICS, CSV)

**Started:** 2026-12-18  
**Branch:** laura/offline-ai-tasks  
**Scope:** Lossless JSON round-trip for 222-task dataset; ICS/CSV honest-but-lossy interchange.

---

## Plan

1. ✅ Copy 222-task dataset to test resources
2. ✅ Create progress file
3. ✅ Implement JSON format (lossless) + import/export
4. ✅ Implement ICS format (lossy) + import/export
5. ✅ Implement CSV format (lossy) + import/export
6. ⏳ Create SAF UI (CreateDocument/OpenDocument)
7. ⏳ Wire ReminderScheduler for imported tasks
8. ⏳ Comprehensive tests: 222 JSON round-trip, CSV round-trip, ICS RRULE, malformed inputs
9. ⏳ Full gate: testDebugUnitTest, lintDebug, assembleDebug, assembleDebugAndroidTest
10. ⏳ Commit and push once at end

---

## Files Created

### 1. `data/port/TaskJsonFormat.kt` (lossless)
- **Format:** `pocket-assistant-tasks` v1 schema
- **Fields:** id, itemId, title, details, dueAtLocal, timeZone, recurrence, recurrenceAnchor, feb29Policy, isDone, createdAt, completedAt, updatedAt
- **Parse:** validates schema, version, all fields; throws `ImportFormatException` on failure
- **Duplicate policy:** last write wins by file order (upsert, no duplicates created)
- **Transaction:** all-or-nothing; parse failure before any write

### 2. `data/port/TaskIcsFormat.kt` (lossy)
- **Format:** RFC 5545 VCALENDAR with VTODO components
- **Fields:** UID (id), SUMMARY (title), DUE (UTC timestamp), DTSTAMP, RRULE, STATUS
- **Losses:** no notes, no completedAt, no updatedAt, no feb29Policy, no anchor, no local time (uses device zone)
- **Parse:** validates VCALENDAR structure, required fields; throws on missing/malformed
- **Duplicate policy:** same as JSON (last write wins)
- **Transaction:** all-or-nothing

### 3. `data/port/TaskCsvFormat.kt` (lossy)
- **Format:** RFC 4180 CSV, UTF-8, header row required
- **Columns:** id, title, dueAtLocal, timeZone, recurrence, recurrenceAnchor, isDone, createdAt (8 columns)
- **Losses:** no details, no updatedAt, no completedAt, no feb29Policy, no itemId
- **Parse:** validates header, 8 fields per row; throws on bad header or row
- **Duplicate policy:** same as JSON (last write wins)
- **Transaction:** all-or-nothing

### 4. `app/src/test/resources/tasks-222.json`
- 222 tasks (copied from /tmp/tasks-222.json)
- 77 annual, 4 Feb-29-2028 with explicit feb29Policy
- 37 completed, 55 Spanish titles
- Timezones: America/New_York, Europe/Madrid
- Exact seconds, multiline notes with accents/quotes/commas/emoji

---

## Next Steps

1. Create SAF UI (CreateDocument for export, OpenDocument for import)
2. Wire ReminderScheduler for imported tasks (scheduling only, no real alarms)
3. Write tests:
   - 222 JSON round-trip field-by-field zero diffs
   - CSV round-trip
   - ICS RRULE/TZID assertions
   - Malformed inputs (truncated JSON, wrong format, bad timezone, bad date) leave DB unchanged
4. Run full gate: testDebugUnitTest, lintDebug (0 errors), assembleDebug, assembleDebugAndroidTest
5. Commit logical changes
6. Write round-2b.md with format contract, duplicate-id behavior, ICS/CSV limits, Sakura steps, alarms-round leftovers
7. Push once at end, check CI at most twice, record run ids, STOP

---

**Last updated:** 2026-12-18 (format implementations complete)

## 2026-12-18 14:45 - Tests fixed
- Fixed 4 failing tests in TaskImportExportTest:
  1. `json parse 222-task dataset preserves all fields with feb29 normalization` - SQLite returns isDone as Integer (0/1), not Boolean
  2. `csv round-trip preserves core fields` - same isDone type issue
  3. `ics round-trip preserves UIDs and summaries` - test was checking for non-existent "status" column
  4. `duplicate ids use last-write-wins policy` - same isDone type issue
- All 13 tests now passing ✓
- Next: Create SAF UI (CreateDocument/OpenDocument) for import/export

## 2026-12-18 14:55 - SAF UI created
- Created ImportExportScreen.kt with SAF-based file picker (CreateDocument/OpenDocument)
- Supports JSON (lossless), ICS (calendar), CSV (spreadsheet) export/import
- Added ImportExportViewModel to expose TaskRepository
- Added navigation route "import_export" in AppNav.kt
- Added menu button in TasksScreen TopAppBar to navigate to import/export
- Compiled successfully ✓
- Next: Run full test suite and lint, then commit and push
