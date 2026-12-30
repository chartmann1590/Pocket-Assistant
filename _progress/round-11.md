# Round 11 — Alarm invisible when notifications denied

Bug (QA 2026-12-22): POST_NOTIFICATIONS denied → alarm rings (sound/vibration)
but shows no UI: no AlarmActivity, no notification.

## Plan
1. Pure decision function `AlarmPresentation.decide(notificationsEnabled, channelImportance, fullScreenAllowed)` → plan enum (FULL_SCREEN_NOTIFICATION / HEADS_UP_NOTIFICATION / DIRECT_ACTIVITY) + settings warning predicate `shouldShowAlarmVisibilityWarning`.
2. `AlarmRingService.onStartCommand()`: when plan is DIRECT_ACTIVITY, launch AlarmActivity directly (same intent shape as the FSI PendingIntent: data pocketalarm://alarm/<taskId>, EXTRA_TASK_ID, EXTRA_TITLE, FLAG_ACTIVITY_NEW_TASK). Best-effort — never stops the ring.
3. Settings: warning row in Alarms section when `alarmEnabled && !notificationsEnabled`, "Open notification settings" button → ACTION_APP_NOTIFICATION_SETTINGS via existing exactAlarmLauncher (refreshes on return).
4. `SettingsUiState.notificationsEnabled` via `NotificationManagerCompat.areNotificationsEnabled()` (works all API levels).
5. Strings EN + ES.
6. Unit tests: all decide() combinations + warning predicate.
7. Gate: `./gradlew testDebugUnitTest`, report counts from XML.

## Do not change
Scheduling math, PendingIntent identity, snooze/dismiss semantics, auto-stop,
exact→inexact fallback, FSI-denied heads-up path, AdMob, billing.

## Log
- 2026-12-24: session start, explored codebase, restored AlarmRingService.kt after accidental overwrite (git checkout), confirmed real code shape (String taskId, AlarmReceiver constants).
- 2026-12-24: backed up 5 target files (*.bak-20261224)
- 2026-12-24: created AlarmPresentation.kt (Plan enum, decide(), shouldShowAlarmVisibilityWarning())
- 2026-12-24: edited AlarmRingService.kt — presentation decision + direct launch in onStartCommand()
- 2026-12-24: edited ViewModels.kt — notificationsEnabled field + reader + wiring
- 2026-12-24: edited SettingsScreen.kt — warning row with Card + button in Alarms section
- 2026-12-24: added 3 string keys to EN + ES strings.xml
- 2026-12-24: created AlarmPresentationTest.kt — 6 tests (all decide() combos + warning predicate)
- 2026-12-24: moved .bak files out of res/ to _backups/ (Gradle resource merger rejects non-.xml)
- 2026-12-24: GATE GREEN — ./gradlew testDebugUnitTest: 391 tests, 0 failures, 0 errors
  - AlarmPresentationTest: 6 tests, 0 failures (XML: TEST-com.charles.pocketassistant.alarm.AlarmPresentationTest.xml)
  - StringParityTest: passed
- 2026-12-24: committed 4aad707, pushed to laura/offline-ai-tasks