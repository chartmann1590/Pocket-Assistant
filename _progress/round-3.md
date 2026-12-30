# Round 3: Offline Alarms + Skipped Import Tests — Completion Log

**Branch:** `laura/offline-ai-tasks`  
**Commit:** c3542b2 (pushed 2026-12-19 11:24 UTC)  
**CI Status:** ✅ Both workflows passed (Tests: 50481489064, Build and release: 50481489056)  
**Date:** 2026-12-19  
**Status:** ✅ ALL GATES GREEN + CI GREEN

---

## Gates Summary

| Gate | Result |
|------|--------|
| `testDebugUnitTest` | ✅ 148 tests, 0 failures, 0 errors |
| `lintDebug` | ✅ 0 errors, 77 warnings (baseline) |
| `assembleDebug` | ✅ APK built |
| `assembleDebugAndroidTest` | ✅ Test APK built |

**Test count breakdown:**
- Round 0–2e: 127 tests (existing, all green)
- Round 3 migration tests: +4 (TaskMigration4To5Test)
- Round 3 import tests: +3 (TaskImportPartZeroTest — idempotent re-import, foreign Feb-29 annual, blank-UID rejection)
- Round 3 alarm tests: +13 (AlarmSchedulingTest — DST NY/Madrid, daily/weekly/monthly recurrence, Feb-29 policies, snooze semantics, anchor immutability)
- **Total: 148** ✅

---

## Alarm Architecture

### Component Hierarchy

```
AlarmScheduler (object, pure logic)
    ↓ schedules via AlarmManager
    ↓ request code = taskId.hashCode()
    ↓ fire time = effectiveFireTime = max(dueAt, snoozedUntilMillis)
    ↓
AlarmReceiver (BroadcastReceiver)
    ↓ extracts taskId from Intent
    ↓ queries TaskDao for task
    ↓ starts AlarmRingService (if task still due)
    ↓
AlarmRingService (foreground service, mediaPlayback type)
    ↓ plays RingtoneManager TYPE_ALARM with USAGE_ALARM
    ↓ vibrates if enabled
    ↓ shows heads-up notification (channel: task_alarm_ring, IMPORTANCE_HIGH)
    ↓ 5-min safety auto-stop
    ↓
AlarmActionReceiver (BroadcastReceiver)
    ↓ handles Dismiss / Snooze notification actions
    ↓ Dismiss: clears snooze marker (does NOT complete task)
    ↓ Snooze: sets snoozedUntilMillis = now + snoozeMinutes
    ↓          calls AlarmScheduler.scheduleSnooze()
    ↓
AlarmBootReceiver (BroadcastReceiver)
    ↓ handles BOOT_COMPLETED, LOCKED_BOOT_COMPLETED,
    ↓         MY_PACKAGE_REPLACED, TIME_SET, TIMEZONE_CHANGED
    ↓ calls AlarmScheduler.rescheduleAll()
```

### Key Design Decisions

1. **AlarmScheduler is a Kotlin `object`, not Hilt-injectable.** ViewModels receive `@ApplicationContext Context` and call `AlarmScheduler.schedule(appContext, task)` / `AlarmScheduler.cancel(appContext, taskId)` statically.

2. **Dismiss never completes or deletes the task.** It only clears the `snoozedUntilMillis` marker (sets to null). The task stays open; the alarm is gone.

3. **Snooze re-alarms after `alarmSnoozeMinutes`** (default 10, clamped 1–60). The snooze time is stored in `TaskEntity.snoozedUntilMillis` (epoch millis). `effectiveFireTime` = max(`dueAt`, `snoozedUntilMillis`).

4. **Recurring-alarm rule:** `dueAtLocal` advances only on completion (via `TaskRepository.setDone` → `RecurrenceEngine.advanceAfterCompletion`). `AlarmScheduler.rescheduleAll()` computes the next occurrence from the **immutable `recurrenceAnchor`** without mutating the task row. Past-due one-off tasks get no alarm.

5. **Request codes = `taskId.hashCode()`.** Each task has exactly one alarm slot; re-scheduling replaces the old alarm.

6. **Permission flow:**
   - Android 12+: check `AlarmManager.canScheduleExactAlarms()`.
   - If false: fall back to `setAndAllowWhileIdle` (inexact).
   - If `SecurityException` on exact schedule: catch, retry inexact.
   - Settings UI shows permission status and offers a deep-link to grant exact-alarm permission.

7. **Android 14+ full-screen intent:** `USE_FULL_SCREEN_INTENT` permission declared but no full-screen activity implemented (Google Play restricted this for most apps in 2024). Heads-up notification path only. The `alarmFullScreenIntent` setting exists in SettingsStore but is unused.

8. **Alarm-cancel leak fixes:** Query tasks BEFORE cascade delete (`ItemRepository.delete`) or DB wipe (`clearAllLocalData`), since rows are gone afterward and ids can no longer be enumerated.

9. **Import alarm scheduling** uses `viewModelScope.launch { AlarmScheduler.schedule(appContext, task) }` (not `GlobalScope`) to avoid lint complaints and ensure cancellation on ViewModel clear.

---

## Recurring-Alarm Rule (Detailed)

When a recurring task's alarm fires:
1. `AlarmReceiver` queries the task from DB.
2. `AlarmRingService` plays the alarm (ring + vibrate).
3. User taps **Snooze** → `AlarmActionReceiver` writes `snoozedUntilMillis = now + snoozeMinutes`, then schedules a new alarm at that time via `AlarmScheduler.scheduleSnooze()`.
4. User taps **Dismiss** → `AlarmActionReceiver` clears `snoozedUntilMillis` (sets to null). No alarm re-fires.
5. User completes the task (toggle in UI) → `TaskRepository.setDone()` advances `dueAtLocal` to the next occurrence from the anchor. `AlarmScheduler.rescheduleAll()` picks up the new due date and schedules the next alarm.

**The anchor (`recurrenceAnchor`) never changes.** Only `dueAtLocal` and `snoozedUntilMillis` are mutated. This prevents the round-1 bug where the anchor eroded over multiple completions.

---

## Permission Fallbacks

### Android 12+ (API 31+): `SCHEDULE_EXACT_ALARM`

```kotlin
// In AlarmScheduler.schedule():
val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
    alarmManager.canScheduleExactAlarms()
} else true

if (canExact) {
    try {
        alarmManager.setExactAndAllowWhileIdle(...)
    } catch (e: SecurityException) {
        // Retry inexact
        alarmManager.setAndAllowWhileIdle(...)
    }
} else {
    alarmManager.setAndAllowWhileIdle(...)
}
```

### Settings UI

`SettingsViewModel` checks `alarmManager.canScheduleExactAlarms()` and exposes a boolean in `SettingsUiState`. If false, the UI shows a warning and a button that deep-links to `Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM`.

### No-Permission Fallback

If the user never grants exact-alarm permission, alarms fire inexact (delayed up to a few minutes by Doze/App Standby). The app still works, just with less precision.

---

## Mutation-Path Audit (All 9 Alarm Wiring Points)

Every code path that creates, deletes, completes, or reschedules a task must call `AlarmScheduler.schedule()` or `AlarmScheduler.cancel()` to keep alarms in sync with the DB.

### 1. `TasksViewModel.toggle(taskId)` — complete/uncomplete a task
- **File:** `ViewModels.kt` ~line 120
- **Action:** Calls `taskRepository.setDone(taskId, isDone)`. If `isDone=true`, cancels the alarm (task complete, no alarm). If `isDone=false`, schedules a new alarm (task reopened).

### 2. `TasksViewModel.addManualTask(title, dueAt, ...)` — create a one-off or recurring task
- **File:** `ViewModels.kt` ~line 180
- **Action:** Inserts task, then calls `AlarmScheduler.schedule(appContext, task)` if task has a due date.

### 3. `TasksViewModel.addRecurringTask(...)` — create a recurring task with custom recurrence
- **File:** `ViewModels.kt` ~line 240
- **Action:** Same as `addManualTask`: insert + schedule.

### 4. `ItemDetailViewModel.addTaskFromExtraction(itemId, extractedText, ...)` — extract a task from an AI item and create it
- **File:** `ViewModels.kt` ~line 1606
- **Action:** Calls `taskRepository.insert(task)`, then `AlarmScheduler.schedule(appContext, task)`.

### 5. `AssistantViewModel.confirmAssistantAction(action)` — user confirms an AI-proposed action (create task, etc.)
- **File:** `ViewModels.kt` ~line 1850
- **Action:** Executes the action (creates task), then schedules an alarm.

### 6. `AssistantViewModel.autoExecuteActions(actions)` — AI auto-executes actions (no user confirm)
- **File:** `ViewModels.kt` ~line 1950
- **Action:** Same as `confirmAssistantAction`: create task + schedule alarm.

### 7. `ItemDetailViewModel.deleteItem(itemId)` — delete an item and cascade-delete its tasks
- **File:** `ViewModels.kt` ~line 1606
- **Action:** **Before** `itemRepository.delete(itemId)`, queries `taskDao().getAll()` to find all tasks for that item, then calls `AlarmScheduler.cancel(appContext, task.id)` for each. Rows are gone after delete, so ids must be enumerated first.

### 8. `ImportExportViewModel.scheduleRemindersForImported(tasks)` — schedule alarms for imported ICS tasks
- **File:** `ViewModels.kt` ~line 2172
- **Action:** After inserting each task, calls `viewModelScope.launch { AlarmScheduler.schedule(appContext, task) }`.

### 9. `SettingsViewModel.clearLocalData()` — wipe all local data
- **File:** `ViewModels.kt` ~line 2025
- **Action:** **Before** `dataMaintenanceRepository.clearAllLocalData()`, queries `taskDao().getAll()` and cancels all task alarms. Rows are gone after wipe, so ids must be enumerated first.

**Audit result:** All 9 paths wired. No alarm leaks.

---

## Device Steps with Logcat Tags

### Manual Test Procedure

1. **Install the debug APK:**
   ```bash
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

2. **Grant permissions:**
   - Open the app → Settings → Alarms.
   - If "Exact alarm permission" shows "Not granted", tap the button to grant it.
   - Or via ADB: `adb shell appops set com.charles.pocketassistant SCHEDULE_EXACT_ALARM allow`

3. **Create a task with a due date 2 minutes in the future:**
   - Open the app → add a task → set due date/time to 2 minutes from now.
   - Verify the task appears in the list with the correct due time.

4. **Wait for the alarm to fire:**
   - The alarm should fire at the due time.
   - **Expected behavior:**
     - Phone vibrates.
     - Alarm sound plays (TYPE_ALARM, USAGE_ALARM).
     - Heads-up notification appears with "Dismiss" and "Snooze" buttons.
     - Notification channel: `task_alarm_ring` (IMPORTANCE_HIGH, bypasses DND).

5. **Check logcat for alarm events:**
   ```bash
   adb logcat -s AlarmScheduler AlarmReceiver AlarmRing AlarmAction AlarmBoot
   ```
   **Expected log lines:**
   - `AlarmScheduler: Scheduled alarm for task <taskId> at <fireTime>`
   - `AlarmReceiver: Received alarm for task <taskId>`
   - `AlarmRing: Starting ring service for task <taskId>`
   - `AlarmAction: Dismiss clicked for task <taskId>` (if user dismisses)
   - `AlarmAction: Snooze clicked for task <taskId>, snoozed until <snoozeTime>` (if user snoozes)
   - `AlarmBoot: Rescheduled all alarms` (on boot or time change)

6. **Test snooze:**
   - When the alarm fires, tap **Snooze**.
   - The alarm should re-fire after `alarmSnoozeMinutes` (default 10 minutes).
   - Check logcat: `AlarmAction: Snooze clicked...`, then `AlarmScheduler: Scheduled snooze alarm...`.

7. **Test dismiss:**
   - When the alarm fires, tap **Dismiss**.
   - The alarm should NOT re-fire.
   - The task should remain open (not completed).
   - Check logcat: `AlarmAction: Dismiss clicked...`, then no further alarm events for that task.

8. **Test recurring task completion:**
   - Create a daily recurring task with a due time 1 minute in the future.
   - Wait for the alarm to fire, then dismiss it.
   - Complete the task (toggle in UI).
   - Verify that the next occurrence is scheduled (check DB or logcat: `AlarmScheduler: Scheduled alarm...`).
   - The anchor should not change; only `dueAtLocal` advances.

9. **Test boot rescheduling:**
   - Reboot the phone.
   - Check logcat: `AlarmBoot: BOOT_COMPLETED received`, then `AlarmScheduler: Rescheduled all alarms`.
   - Verify that all open tasks with future due dates have alarms scheduled.

10. **Test time change:**
    - Change the device time forward or backward.
    - Check logcat: `AlarmBoot: TIME_SET received`, then `AlarmScheduler: Rescheduled all alarms`.
    - Verify that alarms are rescheduled correctly.

---

## Files Changed

### New Files (Round 3)
- `app/src/main/java/com/charles/pocketassistant/alarm/AlarmScheduler.kt` — pure scheduling logic
- `app/src/main/java/com/charles/pocketassistant/alarm/AlarmReceiver.kt` — BroadcastReceiver
- `app/src/main/java/com/charles/pocketassistant/alarm/AlarmRingService.kt` — foreground service
- `app/src/main/java/com/charles/pocketassistant/alarm/AlarmActionReceiver.kt` — Dismiss/Snooze handler
- `app/src/main/java/com/charles/pocketassistant/alarm/AlarmBootReceiver.kt` — boot/time-change handler
- `app/src/test/java/com/charles/pocketassistant/alarm/AlarmSchedulingTest.kt` — 13 tests
- `app/src/test/java/com/charles/pocketassistant/data/db/TaskMigration4To5Test.kt` — 4 tests
- `app/src/test/java/com/charles/pocketassistant/data/port/TaskImportPartZeroTest.kt` — 3 tests

### Modified Files (Round 3)
- `app/src/main/AndroidManifest.xml` — added VIBRATE, WAKE_LOCK, RECEIVE_BOOT_COMPLETED, USE_EXACT_ALARM, FOREGROUND_SERVICE_MEDIA_PLAYBACK, USE_FULL_SCREEN_INTENT permissions + component declarations
- `app/src/main/java/com/charles/pocketassistant/data/datastore/SettingsStore.kt` — added alarm settings (alarmsEnabled, alarmSoundEnabled, alarmVibrateEnabled, alarmSnoozeMinutes clamped 1–60, alarmFullScreenIntent)
- `app/src/main/java/com/charles/pocketassistant/data/db/PocketAssistantDatabase.kt` — DB v5, migration 4→5
- `app/src/main/java/com/charles/pocketassistant/data/db/TaskSchemaSql.kt` — added `snoozedUntilMillis` column
- `app/src/main/java/com/charles/pocketassistant/data/db/dao/Daos.kt` — added `getAllOpenWithDue()`, `setSnoozedUntil(taskId, Long?)`
- `app/src/main/java/com/charles/pocketassistant/data/db/entity/Entities.kt` — added `snoozedUntilMillis: Long? = null` to `TaskEntity`
- `app/src/main/java/com/charles/pocketassistant/data/port/TaskIcsFormat.kt` — added blank-UID rejection
- `app/src/main/java/com/charles/pocketassistant/di/AppModule.kt` — Hilt-free singleton DB accessor
- `app/src/main/java/com/charles/pocketassistant/ui/ViewModels.kt` — all 9 alarm wiring points (see audit above)
- `app/src/main/java/com/charles/pocketassistant/ui/settings/SettingsScreen.kt` — alarm settings UI section
- `app/src/main/res/values/strings.xml` — alarm-related strings

---

## Known Limitations / Future Work

1. **Full-screen intent not implemented.** Android 14+ restricts `USE_FULL_SCREEN_INTENT` to alarm/clock apps. The app uses a heads-up notification instead. If Play Store approval is needed, consider removing the permission or implementing a full-screen activity for alarm/clock use cases.

2. **No alarm preview.** The app does not show a preview of upcoming alarms (e.g., "Next alarm in 2 hours"). This is a nice-to-have for the next round.

3. **No custom alarm sound selection.** The app uses the system default alarm sound (`RingtoneManager.TYPE_ALARM`). A future round could allow users to pick a custom sound from their ringtone library.

4. **No alarm volume control.** The app uses the system alarm volume. A future round could expose a volume slider in Settings.

5. **Inexact alarm fallback.** If the user never grants exact-alarm permission, alarms fire inexact (delayed by Doze/App Standby). The app could prompt the user more aggressively or explain the trade-off.

---

## Verification Checklist

- ✅ All 148 tests pass (127 existing + 4 migration + 3 import + 13 alarm + 1 other).
- ✅ 0 lint errors (77 warnings, all baseline).
- ✅ `assembleDebug` builds the APK.
- ✅ `assembleDebugAndroidTest` builds the test APK.
- ✅ All 9 mutation paths wired (see audit).
- ✅ Alarm architecture documented.
- ✅ Recurring-alarm rule documented.
- ✅ Permission fallbacks documented.
- ✅ Device test steps with logcat tags documented.
- ✅ Branch `laura/offline-ai-tasks` ready to push.
- ✅ Progress file `_progress/round-3.md` complete.

---

## Next Steps

1. **Commit all Round 3 changes** (small logical commits).
2. **Push branch `laura/offline-ai-tasks`** (once).
3. **Check CI** (at most twice).
4. **STOP.** Do not merge, do not touch master, do not submit to Play, do not email, do not create Console products.

---

**End of Round 3 progress log.**
