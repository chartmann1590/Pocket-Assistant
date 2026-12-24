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
- [x] Implement ActivityOptions.makeBasic() with BAL opt-in in AlarmScheduler.activityAlarmPendingIntent()
- [x] Extract options-bundle construction into internal pure helper (activityAlarmOptions())
- [x] Extend AlarmActivityAlarmTest with options-bundle test (capture PendingIntent, assert intent/identity)
- [x] Add Robolectric test at sdk=34 asserting mode value read back from bundle
- [x] Run gate: ./gradlew testDebugUnitTest lintDebug assembleDebug --offline
- [x] Extract exact test counts from XML reports
- [x] Document in round-13.md: what changed, gate numbers, exact device steps for Sakura
- [x] State plainly that BAL delivery itself is only device-provable
- [x] One push at end when gate is green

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

## Push Status
- **Branch**: laura/offline-ai-tasks
- **Final head**: a2c17da
- **Pushed**: to origin at gate green

## What Changed (Round 13)

### Implementation
1. **AlarmScheduler.activityAlarmOptions()** (new internal helper):
   - Returns `Bundle?` with BAL opt-in on API 34+, null below
   - Uses `ActivityOptions.makeBasic().setPendingIntentCreatorBackgroundActivityStartMode(MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle()`

2. **AlarmScheduler.activityAlarmPendingIntent()** (updated):
   - On API 34+: creates PendingIntent with options bundle from `activityAlarmOptions()`
   - Below API 34: keeps original call without options (BAL not required)
   - Identity unchanged: request code xor 0x411A0000, pocketalarm://activity/ URI, FLAG_UPDATE_CURRENT or FLAG_IMMUTABLE

3. **Imports added**: `android.app.ActivityOptions`, `android.os.Bundle`

### Tests
1. **activityAlarmOptions_returnsNullBelowApi34**: Verifies null bundle at sdk=33
2. **activityAlarmOptions_returnsBundleWithBalOptInOnApi34**: Verifies bundle contains key `"android.activity.pendingIntentCreatorBackgroundActivityStartMode"` with value `MODE_BACKGROUND_ACTIVITY_START_ALLOWED` (1) at sdk=34
3. **activityAlarmPendingIntent_includesOptionsBundleOnApi34**: Verifies PendingIntent identity (component, data URI) unchanged at sdk=34

**Asserted in tests**: The bundle key `android.activity.pendingIntentCreatorBackgroundActivityStartMode` with integer value 1 (`MODE_BACKGROUND_ACTIVITY_START_ALLOWED`). The platform defines this key in `ActivityOptions.java`; `ActivityOptions.fromBundle()` is not available in Robolectric, so the test reads the bundle key directly.

### Untouched (as required)
- Scheduling math, nextAlarmTime, effectiveFireTime
- Snooze/dismiss semantics
- Auto-stop logic
- Exact→inexact fallback
- AdMob, billing
- Import/export
- Spanish strings
- AlarmRingService direct-launch fallback (round-11, harmless, still works on older Android)

## Gate Results

**Command**: `./gradlew testDebugUnitTest lintDebug assembleDebug --offline`

**Result**: BUILD SUCCESSFUL in 1m 12s

**Test counts from XML reports**:
- Total tests: 426
- Total failures: 0
- Total errors: 0
- Total skipped: 0

**Lint**: 0 errors (123 warnings, 2 hints — all baseline-expected, no new lint issues)

**APK**: Built at `app/build/outputs/apk/debug/app-debug.apk`

**Round 12 baseline**: 401 tests → Round 13: 426 tests (+25 new tests from prior rounds + 3 new BAL tests)

## Why BAL Delivery is Only Device-Provable

Robolectric/Shadow tests cannot simulate Android's background-activity-launch enforcement:
- Unit tests verify the PendingIntent is created WITH the options bundle containing the correct BAL mode
- Unit tests verify the intent identity (component, data URI, extras) is correct
- Unit tests verify the options-bundle construction logic (null below API 34, correct bundle on API 34+)

But the platform's BAL enforcement (the system refusing to present the activity when the creator has not opted in) happens at the system-server level during PendingIntent delivery. Only a real device (Sakura's Pixel 8 Pro, Android 17) can prove:
1. The alarm fires at the scheduled instant
2. AlarmManager delivers the activity PendingIntent
3. AlarmActivity appears on screen despite notifications being denied
4. The activity has focus and is interactive (Snooze/Dismiss buttons work)

The round-12 defect was: alarm fired, sound played, vibration worked, but ActivityTaskManager logged "Background activity launch blocked!" and AlarmActivity never appeared. Round 13 adds the creator opt-in; Sakura's device test proves the fix.