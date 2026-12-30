# Round 1 — Offline AI tasks: recurrence + timezone-correct scheduling

Date: 2026-12-18. Branch: `laura/offline-ai-tasks` (from master 7886114). Agent: Qwen (text-only).
Brief: docs/BRIEF-laura.md. Tester: Sakura (real Pixel 8 Pro).

## PART 1 — Baseline (toolchain untouched)

Toolchain as found: Gradle wrapper 8.5, AGP 8.3.2, Kotlin 1.9.24, compileSdk 36.

`./gradlew testDebugUnitTest lintDebug assembleDebug` as-is: **BUILD SUCCESSFUL** (3m 36s),
47 tests / 0 failures, 69 lint issues (0 errors), APK 288 MB.

Notes: MLKit / digital-ink / aicore / kotlin-stdlib-2.1.0 ship Kotlin 2.1.0 metadata while
the project compiles with 1.9.24. `-Xskip-metadata-version-check` (already in
app/build.gradle.kts at eb33fe1) suppresses the hard failure. No toolchain change was
needed in round 1 — the baseline was green as-is.

One environment fix: `./gradlew` lacked the execute bit on this checkout
(`Permission denied`); committed as its own tiny commit (10f4788). No content change.

---

## PART 2 — What changed

### 2.1 Time representation (the core decision)

**A recurring task's canonical time is a wall-clock anchor, not an instant:**

- `dueAtLocal` — ISO local date-time **with seconds**, e.g. `2027-03-15T09:00:00`
  (seconds always emitted; `LocalDateTime.toString()` drops `:00` seconds, so the
  engine uses an explicit `DateTimeFormatter`).
- `timeZone` — IANA id, e.g. `Europe/Madrid`.

Storing only epoch millis for recurring times is a failure mode: an annual 09:00
Europe/Madrid task must fire at **09:00 Madrid local time** after DST changes and after
export/import. An instant is DST-bound and zone-bound; wall time + zone is not.

`dueAt` (epoch millis) is still stored and kept in sync for every task — existing
queries, sorting and `DirectAnswerEngine` keep reading it unchanged. For recurring
tasks it is a *derived* cache of the anchor's first occurrence; for legacy rows it is
the only time and stays as-is (migration leaves it NULL-safe).

### 2.2 Recurrence engine (`data/recurrence/`)

`Recurrence.kt` — `Recurrence` (NONE, DAILY, WEEKLY, MONTHLY, ANNUAL) and
`Feb29Policy` (FEB_28, MAR_1, SKIP) enums with `fromName` defaults.

`RecurrenceEngine.kt` — pure Kotlin, no Android deps, fully JVM-testable:

- `nextOccurrence(recurrence, dueAtLocal, timeZone, afterMillis, feb29Policy): Long?`
  — first occurrence **strictly after** `afterMillis`.
- `occurrencesInWindow(...)` — ascending, de-duplicated instants in `[start, end)`;
  NONE returns the single due date when inside the window.
- `advanceAfterCompletion(...)` — delegates to `nextOccurrence`; **the anchor is never
  mutated**, so completing a task never loses its month/day + wall time + zone identity.
- `millisToLocalString` / `localStringToMillis` — seconds-precision conversion.

Rules:

- **ANNUAL** anchors on month/day + local time.
- **Feb 29** is resolved per-task via `resolveFeb29Fallback(base, targetYear, policy)`:
  leap year -> Feb 29; `FEB_28` -> Feb 28; `MAR_1` -> Mar 1; `SKIP` -> no occurrence
  that year (the year loop continues, so SKIP from a 2028-02-29 anchor next fires
  2032-02-29). All three ANNUAL call sites go through this one function.
- **DST spring-forward gap** (e.g. 02:30 doesn't exist): shift forward to the first
  valid instant of the new offset (`ZonedDateTime.of` semantics).
- **DST fall-back overlap** (e.g. 02:30 occurs twice): pick the **first** occurrence
  (earlier offset).
- **MONTHLY** clamps month-end: a 31st anchor fires on 30/28/29 as appropriate.
- Exact-second preservation throughout (millis truncated, never rounded).

### 2.3 Real, non-destructive Room migration (2 -> 3)

- `TaskEntity` gains 6 **defaulted** columns: `recurrence` ("NONE"), `timeZone` (null),
  `dueAtLocal` (null), `feb29Policy` ("FEB_28"), `updatedAt` (0L), `completedAt` (null).
  All 14 existing construction sites compile unchanged.
- `data/db/TaskSchemaSql.kt` — single source of truth: the v2 CREATE TABLE and the
  v2->v3 ALTER list, shared by the app migration and the test so they cannot drift.
- `migration2To3` (registered in `AppModule` alongside `migration1To2`):
  6 × `ALTER TABLE tasks ADD COLUMN` + backfill `UPDATE tasks SET updatedAt = createdAt
  WHERE updatedAt = 0`. Database version bumped 2 -> 3.
- **TaskMigration2To3Test** (plain JVM, `org.xerial:sqlite-jdbc:3.41.2.2`): creates the
  old schema, inserts rows, runs the real ALTER statements, asserts rows intact and the
  backfill applied. 3 tests.

### 2.4 DAO + repository wiring

- `TaskDao.setDone` now stamps `updatedAt` + `completedAt`; new `updateRecurringDueAt`
  and `getById` queries.
- `TaskRepository.setDone`: completing a recurring task advances `dueAt`/`dueAtLocal`
  to the next occurrence (anchor untouched); `completedAt` records the completion.

### 2.5 Minimal UI wiring

- `TasksScreen`: the add-task row gains a **Repeat** icon button opening a DropdownMenu
  (Once / Daily / Weekly / Monthly / Annually). Icon tints when a repeat is selected;
  selection resets to Once after each add.
- `TasksViewModel.addRecurringTask(title, dueAtLocal, timeZone, recurrence)`: seeds
  `dueAtLocal` from `LocalDateTime.now()` (seconds precision, device zone id), sets
  `dueAt` via `RecurrenceEngine.localStringToMillis`, stores `recurrence` + `timeZone`.
  NONE keeps the existing `addManualTask` path.

### 2.6 Commits (small, logical)

| Commit | What |
|---|---|
| 10f4788 | gradlew chmod +x (environment fix only) |
| bcad264 | recurrence engine + enums + 24 tests |
| 40a18c2 | Room migration 2->3, entity, schema SQL, migration test |
| a8efaad | DAO + repository recurrence bookkeeping |
| e063623 | minimal UI: repeat picker + addRecurringTask |

---

## PART 3 — What was proved (final gate, 2026-12-18)

`./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest`
→ **BUILD SUCCESSFUL** (1m 15s incremental).

Test counts read from `app/build/test-results/testDebugUnitTest/TEST-*.xml`:

| Suite | Tests | Failures | Errors |
|---|---|---|---|
| RecurrenceEngineTest | 24 | 0 | 0 |
| TaskMigration2To3Test | 3 | 0 | 0 |
| ModelConfigTest | 11 | 0 | 0 |
| AssistantDateTimeParserTest | 10 | 0 | 0 |
| UpdateDeciderTest | 9 | 0 | 0 |
| AiRouterTest | 6 | 0 | 0 |
| OllamaUrlNormalizerTest | 6 | 0 | 0 |
| AiJsonParserTest | 5 | 0 | 0 |
| **Total** | **74** | **0** | **0** |

- Migration tests: old schema created, rows inserted, real ALTERs run, rows intact,
  backfill verified — proves the migration is non-destructive.
- Engine tests cover: every Feb-29 policy (incl. SKIP crossing a non-leap year),
  DST spring-forward gap and fall-back overlap in **both** America/New_York and
  Europe/Madrid, exact-second preservation (incl. the `:00`-seconds formatter case),
  completion-advance without losing the anchor, window iteration half-open semantics.
- Lint: **0 errors**, 68 warnings (baseline covers 28 more); **no warnings in any
  new or changed file** (checked against lint-results-debug.txt).
- `assembleDebugAndroidTest` compiles the Hilt + Compose UI test sources (the Sakura
  androidTest suite) — they are not *run* locally (no device here).

**CI (branch pushed 2026-12-18, checked twice):**

- **Tests** — run 50246319869 — **success** (10m 32s).
- **Build and release** — run 50246319941 — **success** (4m 52s).

Not verified locally (no device in this environment): the app running on a Pixel,
the migration on a real installed database, and any visual/UI behaviour. Those are
Sakura's steps below.

---

## PART 4 — Device-test steps for Sakura (Pixel 8 Pro)

1. **Install over an existing v2 database (migration smoke test).**
   - Install the current master build first (or any build with the v2 schema) and add
     2–3 tasks, some with due dates.
   - Then install the round-1 debug APK over it (same signature, no uninstall).
   - Open Tasks: all old tasks must still be there, with their titles and due dates.
   - (Optional, if adb is available:) `adb shell "run-as com.charles.pocketassistant
     sqlite3 databases/pocket_assistant.db 'PRAGMA user_version;'"` → expect `3`.
2. **Add a recurring task.**
   - Tasks tab → type a title → tap the Repeat icon → pick **Annually**.
   - Tap Add. The Repeat icon should stay tinted until the next add (it resets after).
   - The task appears in Upcoming with today's date.
3. **Complete a recurring task → it advances.**
   - Toggle the recurring task done. It moves to Done.
   - Toggle it back open (or check the Upcoming tab): its due date should now be
     **tomorrow** (DAILY) or **next week/next year** per the pattern — not stuck on the
     old date. The anchor is preserved, so completing again keeps advancing correctly.
4. **Timezone sanity (optional, quick).**
   - Settings → change the device time zone to e.g. Europe/Madrid, back to America/New_York;
     recurring task due dates must not shift by an hour (they are wall-time anchored).
5. **Regression pass.**
   - Non-recurring add/complete/delete still works as before.
   - Chat task creation (DirectAnswerEngine) still works — it reads `dueAt` as before.
   - Reminders still fire for tasks with due dates (ReminderScheduler is unchanged).

Report anything that fails with the exact step number; do not fix on device.

---

## PART 5 — Left for round 2

1. **ReminderScheduler recurrence wiring** — reminders currently fire once from the
   stored `dueAt`; recurring tasks need per-occurrence reminder scheduling (the engine's
   `occurrencesInWindow` is ready for this).
2. **Import/export** — lossless round-trip of the full task model (id, title, details,
   dueAtLocal, timeZone, recurrence, recurrenceAnchor, feb29Policy, isDone, createdAt,
   updatedAt, completedAt). Representation above is the contract to export.
3. **Recurrence editing UI** — round 1 only supports choosing recurrence at add time;
   editing an existing task's pattern (and its Feb-29 policy) is round 2.
4. **Feb-29 policy selector UI** — the engine supports FEB_28 / MAR_1 / SKIP per task;
   the UI only exposes the default (FEB_28) today.
5. **`recurrenceAnchor` column** — the brief names this field; round 1 derives the
   anchor from `dueAtLocal` (month/day + wall time) instead of a separate column. If a
   separate anchor is wanted (e.g. anchor ≠ first occurrence), add it in round 2 and
   keep the engine's `resolveFeb29Fallback` as the single resolution point.

**STOP here. Round 1 is complete; do not start import/export or round-2 items.**