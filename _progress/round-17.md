# Round 17: Task Lists, Enhanced Import/Export, SplenDO Import

## Objective
- Add task LIST support (color-coded, importable)
- Enhance JSON/ICS/CSV import/export to carry lists
- Create SplenDO `.tasksbak` importer
- Work on branch `laura/offline-ai-tasks`

## Requirements

### Part A (Model)
- Add `listName: String? = null` to `TaskEntity`
- Derive list color via deterministic hash of lowercase name (palette of 8+ colors) in `data/lists/ListColors.kt`
- Add Room migration for new column (v5 -> v6)
- Update UI to show list chips and filter by list
- Ensure `TaskSnapshot` (used in BulkTaskApplier) includes `listName`

### Part B (Import/Export)
- JSON: Add `"list"` field; import/export must be lossless and backward compatible
- CSV: Add "List" as a 14th column; parser must handle 13 (legacy) and 14 columns
- ICS: Map list to CATEGORIES
- Paste-text: Support list field if parsing JSON/CSV

### Part C (SplenDO Import)
- New importer for `.tasksbak` (SQLite)
- Read `Tasks` table (`tName`, `tDue`, `tHasDueHour`, `tDone`, `tTaskListID`, `tRepeatMode`, `tRepeatMultiplier`, `tRepeatPeriod`)
- Resolve list names defensively
- Map recurrence (5 -> ANNUAL, 6 -> custom mapping or simplify)
- Use standard Android `SQLiteDatabase` (read-only)

### Testing
- Pin `ListColors` stability, JSON/CSV round-trips, and SplenDO importer logic against a synthetic database
- Maintain the existing test suite (415 tests)

## Implementation Plan
1. Create `data/lists/ListColors.kt` with color palette and hash function
2. Update `TaskEntity` to include `listName`
3. Implement Room migration v5 -> v6 in `AppModule.kt`
4. Update `TaskJsonFormat` to include list field
5. Update `TaskCsvFormat` to add List as 14th column
6. Update `TaskIcsFormat` to map list to CATEGORIES
7. Update `BulkTaskApplier`'s `TaskSnapshot` to include `listName`
8. Implement `data/port/SplenDoImporter.kt` with SQLite reading logic
9. Add UI elements (chips/filters) to `TasksScreen.kt`
10. Add unit tests for ListColors, JSON/CSV round-trips, SplenDO importer
11. Run tests, update progress, and commit

## Status
- **In Progress**: Starting implementation
- **Blocked**: (none)
- **Completed**: (none)

## 2026-12-26 19:20 — SplenDO importer + Robolectric tests green
- NEW: data/port/SplenDoImporter.kt — .tasksbak (SQLite) importer. Read-only open, magic-header
  check, defensive list-table discovery (any *list* table with id+name cols), pure mappers
  (mapRepeatMode incl. mode-6 heuristic, mapDueMillis date-only->09:00 pin, resolveListName).
- NEW: test/data/port/SplenDoImporterTest.kt — 17 Robolectric tests (synthetic .tasksbak on disk):
  recurrence mapping, date-only pinning, list resolution, done/completedAt, blank-title skip,
  no-list-table fallback, source-file immutability, bad-file rejection. ALL PASS (17/17).
- Fixed: backup .bak files inside app/src/ were breaking mergeDebugResources -> moved to
  _progress/backups-20261226/.
- Next: SplenDO UI wiring in ImportExportScreen + list selection/filter UI in TasksScreen.

## 2026-12-26 19:30 — SplenDO import UI wired
- ImportExportScreen.kt: new splendoImportLauncher (OpenDocument -> copy SAF stream to temp
  file -> SplenDoImporter.importTasks -> TaskImportCommit.commit + scheduleRemindersForImported),
  new FormatButton "SplenDO". strings.xml: impexp_import_splendo_title/subtitle added.
- compileDebugKotlin: BUILD SUCCESSFUL.
- Next: list selection at task creation + list filter UI in TasksScreen.

## 2026-12-26 19:40 — TasksScreen list selection + filter UI
- ViewModels.kt: TasksViewModel.listNames = taskRepository.observeListNames().stateIn(...).
- TasksScreen.kt:
  - List picker: Label icon button next to Repeat; dropdown lists existing lists
    (colored via ListColors) + "All" (clears). selectedList state; passed into
    PendingTaskSnapshot.listName and all 3 direct-create paths; reset after create.
  - Filter row: FilterChips ("All" + one per list name) above the task list;
    filterList state filters the tab's list before display; chip tinted with
    ListColors.colorForList.
  - strings.xml: tasks_cd_pick_list, tasks_filter_all, tasks_filter_list_header,
    tasks_list_label added.
- compileDebugKotlin: BUILD SUCCESSFUL.
- Next: full test suite run.

## 2026-12-26 19:50 — Full suite green (446 tests, 0 failures)
- StringParityTest failed on new keys -> added ES translations:
  impexp_import_splendo_title/subtitle, tasks_cd_pick_list, tasks_filter_all,
  tasks_filter_list_header, tasks_list_label.
- ./gradlew :app:testDebugUnitTest -> BUILD SUCCESSFUL, 446 tests, 0 failures
  (baseline was 415+; Round 17 adds 17 SplenDO + 14 list-support tests).
- Next: progress file final update, commit, push.

## Final (20:05)
- Staging reviewed and cleaned: excluded .litertlm-0.21.0/ class files,
  .bak-* files, _backups/, scratch extract-*.json files.
- Committed 5de2b11 "Round 17: task lists, SplenDO import, enhanced
  import/export" - 21 files, +1481/-34.
- Pushed to origin/laura/offline-ai-tasks (1127a8e..5de2b11).
- ROUND 17 COMPLETE. 446 tests green.
