# Round 13: BAL opt-in for AlarmManager activity PendingIntent

## Objective
Fix background activity launch (BAL) blocking for alarm presentation: since Android 14 (API 34), the PendingIntent creator must opt in to background activity launch, otherwise AlarmManager cannot present activities even when the alarm fires correctly.

## Root Cause (from Sakura's device log on Pixel 8 Pro)
- Round 12's dual registration works at schedule time (both alarms registered at same instant)
- At fire time: alarm rings (tone + vibration) but AlarmActivity NEVER appears
- Logcat at fire: "Background activity launch blocked! goo.gle/android-bal" with callingPid -1
  - This is AlarmManager delivering the activity PendingIntent (dat=pocketalarm://activity/...)
  - The START record carries task t-1 (no task created)
- After waking, only MainActivity in stack; Tasks list visible

## The Fix (Part 1, product change)
In AlarmScheduler.activityAlarmPendingIntent(), create the PendingIntent WITH creator BAL opt-in on API 34+:

```kotlin
val options = ActivityOptions.makeBasic()
    .setPendingIntentCreatorBackgroundActivityStartMode(
        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
    .toBundle()
PendingIntent.getActivity(context, code, intent, flags, options)
```

- Guard with Build.VERSION.SDK_INT >= 34 (minSdk is 26; below 34 keep current call)
- Import android.app.ActivityOptions
- Do NOT change: identity (request code xor 0x411A0000, pocketalarm://activity/ URI, FLAG_UPDATE_CURRENT/FLAG_IMMUTABLE), dual-registration condition, cancel() behavior, scheduling math
- Leave round-11 direct-launch fallback in AlarmRingService as is (harmless, still works on older Android)

## Tests (Part 2)
Robolectric/Shadow tests cannot prove BAL delivery (device proves that), but pin everything around it:

1. Existing AlarmActivityAlarmTest stays green (same identity/instant as round 12)
2. New test that would fail if options bundle were dropped:
   - Capture PendingIntent via ShadowPendingIntent
   - Assert its saved intent/identity
   - Reflection-free seam: extract options-bundle construction into internal pure helper
     e.g. AlarmScheduler.activityAlarmOptions(): Bundle? returning null below API 34 and a bundle whose ActivityOptions carries MODE_BACKGROUND_ACTIVITY_START_ALLOWED on 34+
3. Robolectric test at sdk=34 asserting the mode value read back from the bundle:
   - ActivityOptions.fromBundle(bundle).pendingIntentCreatorBackgroundActivityStartMode
   - If read-back API differs, assert the bundle key the platform defines
   - Document exactly what was asserted

## Gate
- Full gate: ./gradlew testDebugUnitTest lintDebug assembleDebug --offline
- Counts from test XML (report numbers)
- Lint 0 errors

## Checkboxes
- [x] Read brief and round-12 progress file
- [x] Write this _progress/round-13.md FIRST and commit it
- [ ] Implement ActivityOptions.makeBasic() with BAL opt-in in AlarmScheduler.activityAlarmPendingIntent()
- [ ] Extract options-bundle construction into internal pure helper (activityAlarmOptions())
- [ ] Extend AlarmActivityAlarmTest with options-bundle test (capture PendingIntent, assert intent/identity)
- [ ] Add Robolectric test at sdk=34 asserting mode value read back from bundle
- [ ] Run gate: ./gradlew testDebugUnitTest lintDebug assembleDebug --offline
- [ ] Extract exact test counts from XML reports
- [ ] Document in round-13.md: what changed, gate numbers, exact device steps for Sakura
- [ ] State plainly that BAL delivery itself is only device-provable
- [ ] One push at end when gate is green

## Constraints
- Do not change: scheduling math, snooze/dismiss semantics, auto-stop, exact→inexact fallback, AdMob, billing, import/export, Spanish
- No CI-status/docs-only commits
- English only
- Branch: laura/offline-ai-tasks ONLY
- One push at end
- No .bak-* or scratch files

## Device Test Steps for Sakura (after gate green)
1. Notifications denied on Sakura (Pixel 8 Pro, Android 17)
2. Create task due in ~8 minutes
3. Phone asleep
4. At fire time: AlarmActivity should appear on screen (sound + vibration + UI)
5. Tap Snooze: re-rings in 5 minutes with UI again
6. Tap Dismiss: leaves task open (no completion)

Note: BAL delivery itself is only device-provable. Unit tests pin the mechanism (options bundle construction, PendingIntent identity) but cannot simulate the platform's BAL enforcement. Sakura's device test is the proof.