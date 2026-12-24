# Round 9 — CSV re-import breaks on the app's own export (multiline fields)

Branch: `laura/round-9-csv-multiline` from bea8402 (round-8 head). English-only notes.

## Problem (device evidence, Dec 24, Pixel 8 Pro, round-8 build bea8402)

Checklist B fresh-data leg: after `pm clear` + onboarding skip (0 tasks), importing
the app's OWN CSV export of the 228-task set (exported Dec 20 by this app,
`/sdcard/Download/tasks-1797802606344.csv`, 13-column header, RFC 4180) fails in-app:

> "Import failed: Row #1 has 2 fields (expected 13)" and imports 0 tasks.

The file is well-formed: header row has 13 fields; every data record's details
field is a quoted multiline value (embedded newlines, commas, doubled quotes).

## Root cause (verified in code this session)

`app/src/main/java/com/charles/pocketassistant/data/port/TaskCsvFormat.kt`:

- `splitCsvLine(csv, start)` (line ~252) is a character-level RFC 4180 parser that
  correctly returns all fields of ONE full record, including multiline quoted fields.
- But `parse()` (line ~81) advances with `lineIndex = findLineEnd(csv, lineIndex)`
  (line ~111) — the end of the record's FIRST physical line, not the end of the
  record. Next iteration starts mid-record (physical line 2 of the details field),
  which parses as 2 fields → `Row #1 has 2 fields (expected 13)` and 0 imports.
- Any record with an embedded newline in a quoted field breaks the import — i.e.
  every record of a real export, since task notes are multiline.
- Existing unit tests never fed a multiline field through `parse()`.

## Fix plan

1. `splitCsvLine` returns fields AND the index just past the record terminator
   (`CsvLineSplit` data class: `fields` + `end`).
2. `parse()` uses that end for both the header record and every data row; rows are
   counted as RECORDS, not physical lines. Error messages/row numbering unchanged
   for genuinely malformed rows; header acceptance (13-col + legacy 8-col),
   per-field unescaping, and all validation unchanged.

## Tests to add (in TaskImportExportTest.kt)

1. Round-trip: tasks with embedded newlines, commas, doubled quotes, trailing empty
   line, unicode/emoji, empty details → write via `TaskCsvFormat.export`, parse back,
   assert field-for-field equality of all 13 columns for every task.
2. Literal fixture mirroring the real export shape (13-col header + 3 records with
   multiline details) → expected count and fields.
3. Malformed: a record with too few fields AFTER a valid multiline record reports
   that record's index (record numbering, not physical lines).
4. Legacy 8-column file with a multiline field also parses.

## Gate

`./gradlew testDebugUnitTest testDebugBridgeContract lintDebug assembleDebug --offline`,
counts from `app/build/test-results/*/TEST-*.xml`. Nothing outside the CSV parser +
its tests unless a test proves another defect of the same shape.

## Device steps for Sakura (NOT done here — device testing must happen on hardware)

Preconditions:
- Install the round-9 build (this branch head) on the Pixel 8 Pro that showed the defect.
- Keep `/sdcard/Download/tasks-1797802606344.csv` (the Dec 20 export of the 228-task set).

Steps (checklist B fresh-data leg):
1. Rebuild + install; `adb shell pm clear com.charles.pocketassistant` (fresh data, 0 tasks).
2. Launch app, skip onboarding; confirm 0 tasks.
3. Import → CSV → the app's own export from Download. Expect **"Imported 228 tasks"**
   (or the then-current task count), NOT "Import failed: Row #1 has 2 fields".
4. Spot-check a multiline-details task (e.g. a task whose notes contain line breaks):
   compare its notes field-for-field against the CSV export record (the quoted field).
5. Re-export JSON from the app and diff against the pre-clear JSON export of the same
   set (field-by-field); expect no differences in preserved fields (CSV is documented
   honest-but-lossy only for what CSV cannot preserve).
6. Capture logcat lines around the import (TaskCsvFormat / import screen) as evidence.

Report back: pass/fail per step, screenshot of the import result line, and the diff result.

## Results (this session, Dec 24, 2026)

- Fix: `TaskCsvFormat.kt` — `splitCsvLine` now returns `CsvLineSplit(fields, end)`;
  `parse()` advances by `record.end` (just past the record's CRLF/LF terminator) for
  both header and data rows. Blank-record skip added (a trailing newline no longer
  creates a phantom record). Header acceptance, unescaping, validation, and error
  format unchanged; row numbers now count RECORDS, not physical lines.
- Tests added (4) in `TaskImportExportTest.kt`:
  1. round-trip with embedded newlines, commas, doubled quotes, trailing empty line,
     unicode/emoji, empty details → field-for-field equality of all 13 columns;
  2. literal fixture mirroring real export shape (13-col header + 3 records with
     multiline details);
  3. malformed record after a valid multiline record reports that record's index
     (record numbering, not physical lines);
  4. legacy 8-column file with multiline field parses.
- Gate: `./gradlew testDebugUnitTest testDebugBridgeContract lintDebug assembleDebug --offline`
  → **BUILD SUCCESSFUL**.
  - testDebugUnitTest: tests=385 skipped=0 failures=0 errors=0 (from XML; baseline 381 + 4 new)
  - testDebugBridgeContract: tests=22 skipped=0 failures=0 errors=0
  - lintDebug: no new issues (118 warnings, 2 hints, all pre-existing; the
    "118 errors/warnings listed in baseline but not found" notice is pre-existing
    baseline drift, not introduced by this change; the litertlm Kotlin metadata
    version lines are pre-existing dependency warnings, not errors in our code)
  - assembleDebug: APK built successfully.
- Commits on branch `laura/round-9-csv-multiline` (from bea8402):
  - d9b0fc0 Round 9: fix CSV parse() record advance for multiline quoted fields
  - 5556e73 test(csv): add multiline round-trip, fixture, malformed, and legacy tests for record-advance fix
  - e1669aa test(csv): fix malformed-record fixture to match 13-field schema
- Nothing outside the CSV parser + its tests was touched. ICS/JSON parsers untouched.
- Device steps above are WRITTEN for Sakura, NOT executed here (no device in this session).
