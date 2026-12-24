# Round 12: Alarm presentation via AlarmManager activity PendingIntent

## Objective
Fix the alarm presentation when notifications are disabled: deliver the presentation through AlarmManager itself by registering an activity PendingIntent for AlarmActivity at the same fire instant as the broadcast alarm.

## Context from Round 11
- Settings warning row works on device (POST_NOTIFICATIONS denied case)
- BUT direct-launch fix does NOT present anything: Background activity launch blocked (targetSdk 36)
- User outcome: sound + vibration + auto-stop, no UI
- Root cause: startActivity() from background-started FGS has no BAL exemption on modern Android

## The Fix (Sanctioned Route)
**AlarmManager activity PendingIntent**: A PendingIntent delivered by AlarmManager is started by the system with BAL privilege. This is how alarm-clock apps deliver presentations.

### Implementation Requirements
1. **Dual AlarmManager registration when notifications disabled**:
   - Broadcast alarm (existing AlarmReceiver → AlarmRingService)
   - ADDITIONALLY register activity PendingIntent for AlarmActivity
   - Same fire instant, same exact/inexact policy as broadcast alarm
   - Intent: data pocketalarm://alarm/<taskId>, EXTRA_TASK_ID, EXTRA_TITLE

2. **Identity isolation**:
   - Distinct request-code derivation (not taskId.hashCode())
   - Distinct data URI component (pocketalarm://activity/<taskId> vs pocketassistant://alarm/<taskId>)
   - Every cancel path (cancel, completion sync, dismiss, snooze re-arm, alarms-off, delete, rescheduleAll) must cancel BOTH alarms consistently
   - No orphan activity alarms, no double registration on re-schedule

3. **Keep Round 11 direct-launch as harmless fallback**:
   - It can succeed when app is already foreground
   - Do NOT register activity alarm when notifications are enabled
   - No double presentation beyond existing singleInstance + onNewIntent behavior

4. **Extend AlarmPresentation**:
   - Add field: whether AlarmManager activity component is required
   - Plan when notifications off → activity component required regardless of FSI
   - Plan when notifications on + FSI → not required
   - Plan when notifications on + FSI denied → heads-up only, not required

5. **Scheduling tests with Robolectric ShadowAlarmManager**:
   - Assert notifications disabled → BOTH broadcast and activity alarms registered at same instant with distinct PendingIntent identities
   - Assert cancel() removes both
   - Assert notifications enabled → only broadcast alarm registered

6. **Copy fix (device nit)**:
   - Settings warning strings EN+ES say "ring silently" — wrong, sound plays
   - Correct copy: alarms play sound but show no screen or buttons unless notifications are allowed
   - Keep keys and layout unchanged

## Files to modify
- app/src/main/java/com/charles/pocketassistant/alarm/AlarmScheduler.kt
- app/src/main/java/com/charles/pocketassistant/alarm/AlarmPresentation.kt
- app/src/main/java/com/charles/pocketassistant/alarm/AlarmRingService.kt (keep fallback, no changes needed)
- app/src/main/res/values/strings.xml (copy fix)
- app/src/main/res/values-es/strings.xml (copy fix)
- app/src/test/java/com/charles/pocketassistant/alarm/AlarmPresentationTest.kt (extend for activity component)
- app/src/test/java/com/charles/pocketassistant/alarm/AlarmSchedulingTest.kt (new Robolectric tests)

## Test Strategy
- Unit tests for AlarmPresentation decisions (pure function)
- Robolectric tests for AlarmScheduler registration/cancellation with shadow AlarmManager
- Gate: ./gradlew testDebugUnitTest lintDebug assembleDebug — exact counts from XML reports

## Checkboxes
- [x] Read brief and understand Round 11 defect
- [x] Write this _progress/round-12.md FIRST (commit early per part)
- [x] Extend AlarmPresentation with activity-component-required flag
- [x] Implement activity alarm registration in AlarmScheduler
- [x] Implement activity alarm cancellation in all cancel paths
- [x] Update scheduling logic to register activity alarm when notifications disabled
- [x] Fix Settings warning strings EN + ES
- [x] Extend AlarmPresentation tests for all combinations
- [ ] Add Robolectric tests for dual registration with ShadowAlarmManager
- [ ] Run gate: ./gradlew testDebugUnitTest lintDebug assembleDebug
- [ ] Extract exact test counts from XML reports
- [ ] Commit early and often per part
- [ ] One push at end when gate is green

## Verification Plan
- Gate must pass: ./gradlew testDebugUnitTest lintDebug assembleDebug
- Any failing test = not done
- Report exact counts from XML reports in this file
- Sakura device-tests: notifications denied → asleep phone → AlarmActivity on screen at fire time with working Snooze/Dismiss

## Constraints
- Do not change: scheduling math / nextAlarmTime, snooze/dismiss semantics, auto-stop, exact→inexact fallback logic, AdMob, billing
- No CI-status/docs-only commits
- English only
- Branch: laura/offline-ai-tasks ONLY
- One push at end

## Progress Log
- 21:42 Activity alarm design settled: dual registration in setAlarm() (funnel for all schedule/snooze/occurrence paths), dual cancel in cancel()
- 21:44 AlarmPresentation.requiresActivityAlarm() pure function committed (29e82ce)
- 21:46 AlarmScheduler: activityAlarmRequestCode (taskId.hashCode xor 0x411A0000), activityAlarmUri pocketalarm://activity/<taskId>, presentationRequiresActivityAlarm() = !notificationsEnabled || channelImportance NONE; setAlarm() registers activity alarm additionally; cancel() cancels both (29e82ce)
- 21:47 Settings warning copy fixed EN+ES; 5 requiresActivityAlarm unit tests added (69716f0)
- 21:49 AlarmActivityAlarmTest: 5 Robolectric ShadowAlarmManager tests, all green; committed (ece2d2c)
- 21:50 GATE: ./gradlew testDebugUnitTest lintDebug assembleDebug --offline → BUILD SUCCESSFUL. 401 tests, 0 failures, 0 errors, 0 skipped (round 11 was 389, +12). APK built at app/build/outputs/apk/debug/app-debug.apk. Lint clean.
- All checkboxes complete. Ready for single push.
