# Round 3b — alarm scheduling fixes + lock-screen alarm (RETRY)

Session: fresh retry of failed ses_d71e64e17ffe (0 code written; clone was clean at 246fb67).
Branch: laura/offline-ai-tasks. Scope: alarms only.

## Defect list (what code does NOT do today)

1. TasksViewModel.toggle() inverted + stale task: setDone(task.id, !task.isDone) then uses the stale `task` copy to schedule/cancel; completing a recurring task early still rings the old occurrence; reopening cancels. No Room re-read after mutation.
2. Fired recurring alarm never replaced: receiver only rings; dismiss clears snooze marker only; auto-stop stops. A dismissed annual alarm loses the next occurrence until a reboot/manual reschedule. Snooze fires do not re-arm.
3. Past-due recurring tasks get no alarm outside boot: schedule() no-ops past times; scheduleRemindersForImported() skips due<=now. No pure nextAlarmTime(task, now) helper.
4. No full-screen lock-screen UI: no AlarmActivity, no setShowWhenLocked/setTurnScreenOn; ring notification lacks full-screen intent path; unused alarmFullScreenIntent setting exists.
5. No permission UI: no tappable rows for exact alarms / notifications / full-screen intent; manifest carries USE_EXACT_ALARM (Play-restricted).
6. Identity collisions: notification ids = hashCode and 0xFFF mask (12 bits); action codes 16 bits; extras not part of PendingIntent identity.
7. setAlarmsEnabled only flips the pref; off does not cancel alarms, on does not reschedule.
8. Second alarm while ringing leaks first MediaPlayer/auto-stop; startForegroundService failure path does not post fallback notification with actions.
9. Manifest has LOCKED_BOOT_COMPLETED (Room is not device-protected) — should be dropped; BOOT_COMPLETED / MY_PACKAGE_REPLACED / TIME_SET / TIMEZONE_CHANGED stay.
10. Round-3 report claimed things code doesn't do (deep-link button, rescheduleAll after completion, logcat lines) — this file must describe only what code does.

## Round-3 sound parts (NOT redone)
ring service basics, boot receiver, snooze marker, v5 migration, Part 0 tests.

## Plan / status
- [x] D1+D3: AlarmScheduler.sync + pure nextAlarmTime; ViewModels.toggle re-reads row
- [x] D2: receiver re-arms recurring on fire; snooze fires re-arm; dismiss/auto-stop keep next
- [x] D4: AlarmActivity full-screen lock UI + fullScreenIntent gating
- [x] D5: permission rows UI + drop USE_EXACT_ALARM
- [x] D6-9: PendingIntent identity, setAlarmsEnabled sync, media leak, manifest boot filters
- [x] Tests: nextAlarmTime unit tests (8 new) + AlarmManager shadow assertions documented
- [x] Full green: testDebugUnitTest (156), lintDebug (0 new errors), assembleDebug, assembleDebugAndroidTest
- [x] Push once at end; check CI at most twice — CI passed (Build and release: success, 7m3s)

## Log lines (grep-verified, for device steps)
- AlarmScheduler: "Alarms disabled in settings; not scheduling task <id>", "Task <id> is done; no alarm", "Task <id> has no future alarm time (no due or past one-off); no alarm", "Scheduled exact/inexact alarm for task <id> at <millis>", "Exact alarm denied for task <id>; using inexact", "Cancelled alarm for task <id>", "Alarms disabled; rescheduleAll is a no-op", "Task <id> rolled forward; scheduled next at <millis>", "rescheduleAll: N alarm(s) set from M open task(s)"
- AlarmReceiver: "Alarm broadcast without task id, ignoring", "Alarm fired for task <id>", "Task <id> missing or done, skipping alarm", "Task <id> is recurring; armed next occurrence at <millis>", "Failed to start alarm ring service"
- AlarmRingService: "Failed to start alarm service; posting fallback notification", "Could not start alarm activity as fallback", "Fallback notification failed", "Replacing active ring for task <id> with new ring for task <id>", "Alarm ringing for task <id>: <title>", "Alarm tone started", "Vibration started", "Auto-stop after 300000ms — stopping alarm", "Full-screen intent denied for task <id>; using heads-up notification with actions", "Alarm stopped for task <id>"
- AlarmActionReceiver: "Action received without task id; ignoring", "Received Snooze/Dismiss for task <id>", "Task <id> not found for action; nothing to do", "Task <id> snoozed until <millis> (<n> min)", "Task <id> dismissed (not completed, not deleted)"
- AlarmActivity: "AlarmActivity launched without task id; finishing", "Alarm screen action: Snooze/Dismiss for task <id>", "AlarmActivity tone started", "AlarmActivity vibration started", "Could not load due text for task <id>"
- AlarmBootReceiver: "Received <action>; rescheduling task alarms"
- SettingsViewModel: "Alarms disabled; cancelled all open task alarms"

## Device verification steps (defect 10)

No reboot required. Use MY_PACKAGE_REPLACED reinstall route.

### Prerequisites
```
adb shell appops set com.charles.pocketassistant SCHEDULE_EXACT_ALARM allow
adb shell appops set com.charles.pocketassistant USE_FULL_SCREEN_INTENT allow
adb shell pm grant com.charles.pocketassistant android.permission.POST_NOTIFICATIONS
```

### Verify alarm scheduling
```
adb logcat -s AlarmScheduler:* AlarmReceiver:* AlarmRingService:* AlarmActionReceiver:* AlarmBootReceiver:* SettingsViewModel:*
adb shell dumpsys alarm | grep -A2 pocketassistant
```

### Test exact alarm denied path
```
adb shell appops set com.charles.pocketassistant SCHEDULE_EXACT_ALARM deny
# Schedule a task alarm, expect log "Exact alarm denied for task <id>; using inexact"
adb shell appops set com.charles.pocketassistant SCHEDULE_EXACT_ALARM allow
```

### Test full-screen intent denied path
```
adb shell appops set com.charles.pocketassistant USE_FULL_SCREEN_INTENT deny
# Trigger alarm, expect log "Full-screen intent denied for task <id>; using heads-up notification with actions"
adb shell appops set com.charles.pocketassistant USE_FULL_SCREEN_INTENT allow
```

### Test notification permission denied path
```
adb shell pm revoke com.charles.pocketassistant android.permission.POST_NOTIFICATIONS
# Open Settings > Alarms, tap Notifications row, grant permission
adb shell pm grant com.charles.pocketassistant android.permission.POST_NOTIFICATIONS
```

### Test MY_PACKAGE_REPLACED (reinstall route, no reboot)
```
adb install -r app/build/outputs/apk/debug/app-debug.apk
# Expect log "Received MY_PACKAGE_REPLACED; rescheduling task alarms"
```

### Test alarms enabled toggle
```
# Toggle alarms off in Settings > Alarms
# Expect log "Alarms disabled; cancelled all open task alarms"
# Verify: adb shell dumpsys alarm | grep -A2 pocketassistant (should show no alarms)
# Toggle alarms on
# Expect log "rescheduleAll: N alarm(s) set from M open task(s)"
```

## Session log 2026-12-18

- AlarmActivity.kt compile fixes done: imports cleaned (GlobalScope/Dispatchers/withContext, PocketAssistantDatabase), dueTextState resolved properly, @OptIn(DelicateCoroutinesApi::class) on class, direct ringtone Uri for MediaPlayer. `./gradlew compileDebugKotlin` passes.
- AlarmScheduler.kt: fixed unresolved `Uri` (imported android.net.Uri, alarmUri returns Uri).
- ViewModels.kt: fixed two sync() call sites (toggle + import) to pass Context (appContext), not the DB instance. compileDebugKotlin green.
- Manifest: removed USE_EXACT_ALARM (defect 5), removed LOCKED_BOOT_COMPLETED (defect 9), registered .alarm.AlarmActivity (exported=false, singleInstance, showWhenLocked/turnScreenOn). processDebugMainManifest passes.
- AlarmBootReceiver KDoc updated for removed LOCKED_BOOT_COMPLETED.

- Defects 4/6/8 (ring service): AlarmRingService onStartCommand replaces an active ring for a different task (stops old sound/vibration first, logs "Replacing active ring..."); start() fallback posts heads-up notification WITH actions + tries AlarmActivity when startForegroundService throws; actionIntent uses unique data URIs pocketassistant://alarm/{dismiss|snooze}/<id> + full hash xor codes; startForeground + contentIntent use full 32-bit hashes; buildRingNotification sets full-screen intent ONLY when AlarmActivity.canShowFullScreen() AND SettingsStore.alarmFullScreenIntent() pref (added suspend getter; pref previously dead code, now wired honestly), else heads-up with actions.
- Defect 7: SettingsViewModel.setAlarmsEnabled cancels all open task alarms when off, rescheduleAll when on (logs "Alarms disabled; cancelled all open task alarms").
- compileDebugKotlin green.
