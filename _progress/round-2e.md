# Round 2e: Import defect fixes + real Room integration tests

## Status: IN PROGRESS

## Defects to fix (from round 2d review)
1. **ICS multi-task collapse**: All ICS-imported tasks get `id=""` → DAO REPLACE strategy → only last task survives
2. **Foreign RRULE anchor null**: `recurrenceAnchor=null` for external RRULE imports → completion erodes anchor
3. **rruleFor checks due before anchor**: Completed Feb-29 annual tasks export wrong RRULE when `dueAtLocal` advanced past Feb 29

## Test gap
- Existing tests use plain SQLite JDBC (`DriverManager.getConnection`), NOT real Room database
- Need Room-based integration tests that prove imports actually persist correctly

## Plan
1. Fix defect 1: Derive task id from ICS UID in `TaskIcsFormat.parse()` (line 397: `id = ""` → `id = "ics:$uid"`)
2. Add guard in `TaskImportCommit.commit` to reject blank ids before DAO
3. Fix defect 2: Set `recurrenceAnchor = dueLocal?.format(...)` when recurrence != NONE and no explicit anchor (line 409)
4. Update `TaskRepository.setDone` to persist anchor when column was null (line 91-92)
5. Fix defect 3: Check `recurrenceAnchor` first in `rruleFor()`, fallback to `dueAtLocal` only when anchor is null (line 291)
6. Add Room-based integration tests (Robolectric for JVM, or instrumented tests)
7. Run full test suite: `./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest`
8. Commit changes, update progress, push branch once, check CI at most twice

## Files to modify
- `app/src/main/java/com/charles/pocketassistant/data/port/TaskIcsFormat.kt` (defects 1, 2, 3)
- `app/src/main/java/com/charles/pocketassistant/data/port/TaskJsonFormat.kt` (defect 1 guard)
- `app/src/main/java/com/charles/pocketassistant/data/repository/Repositories.kt` (defect 2 anchor persistence)
- `app/build.gradle.kts` (add Robolectric dependency for Room tests)
- New test file(s) for Room integration tests

## Environment
- Branch: `laura/offline-ai-tasks` (head 4ea2441)
- Never merge, never touch master
- Export: `PATH=/opt/homebrew/bin:$PATH, JAVA_HOME=/opt/homebrew/opt/openjdk@17, ANDROID_HOME=/opt/homebrew/share/android-commandlinetools`
- `local.properties` may contain only `sdk.dir`; never commit it
- Text-only: never read images, never claim visual verification
- English only
- Done means: all gates green with test counts from XML, 0 lint errors, small logical commits, progress file updated
- Push branch once, check CI at most twice, then STOP
- Do not start alarms (next round after this)

## Progress log
- [2026-12-18 00:00] Session started, read context files
- [2026-12-18 00:05] Explored codebase, identified root causes for all 3 defects
- [2026-12-18 00:10] Confirmed test gap: existing tests use plain SQLite, not Room
- [2026-12-18 00:15] Checked Robolectric availability from Maven Central (200 OK)
- [2026-12-18 00:20] Created this progress file, ready to implement fixes