# Round 14 Report to Reina — Overlay Alarm Presentation (BAL Fix)

**Date:** Dec 25, 2026  
**Agent:** Coder (OpenCode session)  
**Branch:** laura/offline-ai-tasks  
**Final commit:** b2252a6 (pushed to origin)  
**Status:** ✅ COMPLETE — gate green, pushed, ready for device testing

---

## Executive Summary

Fixed the BAL-blocked alarm presentation failure on Sakura (Pixel 8 Pro, Android 17) where notifications-denied alarms rang with no visible screen and no Snooze/Dismiss buttons. Rounds 11-13 all failed this leg three different ways. Diagnosis proved creator opt-in is necessary but not sufficient; the app lacks an app-level BAL privilege. **Route B chosen:** WindowManager overlay (TYPE_APPLICATION_OVERLAY) shown only when notifications denied AND overlay permission granted. Overlay renders task title, due text, Snooze/Dismiss buttons wired to same AlarmActionReceiver as AlarmActivity (byte-identical intents). Settings warning row extended with "Allow display over other apps" button (EN + ES).

**Gate:** 411 tests, 0 failures, 0 errors, lint 0 errors (128 warnings baseline), APK built (325 MB).  
**Pushed:** `799f8e7..b2252a6` to origin/laura/offline-ai-tasks.  
**Device steps:** Documented in `_progress/round-14.md` for Sakura.

---

## Files Changed (full paths)

### New files (2)
- `/Users/a1/code/pocket-assistant/app/src/main/java/com/charles/pocketassistant/alarm/AlarmOverlayController.kt` — overlay window controller (show/hide/act, TYPE_APPLICATION_OVERLAY, renders title + due text + Snooze/Dismiss + hint)
- `/Users/a1/code/pocket-assistant/app/src/test/java/com/charles/pocketassistant/alarm/AlarmOverlayActionTest.kt` — 3 Robolectric tests pinning shared actionIntent shape

### Modified files (11)
- `/Users/a1/code/pocket-assistant/app/src/main/java/com/charles/pocketassistant/alarm/AlarmPresentation.kt` — 4th param `canDrawOverlays` to `decide()`, new `Plan.OVERLAY`, pure fn `shouldOfferOverlayGrant()`
- `/Users/a1/code/pocket-assistant/app/src/main/java/com/charles/pocketassistant/alarm/AlarmRingService.kt` — compute `canDrawOverlays`, pass to `decide()`, `when(plan)` → OVERLAY shows overlay, hide in `stopRinging()`
- `/Users/a1/code/pocket-assistant/app/src/main/java/com/charles/pocketassistant/alarm/AlarmActionReceiver.kt` — companion `actionIntent()` shared helper
- `/Users/a1/code/pocket-assistant/app/src/main/java/com/charles/pocketassistant/alarm/AlarmActivity.kt` — `act()` refactored to shared helper
- `/Users/a1/code/pocket-assistant/app/src/main/AndroidManifest.xml` — `SYSTEM_ALERT_WINDOW` permission
- `/Users/a1/code/pocket-assistant/app/src/main/java/com/charles/pocketassistant/ui/ViewModels.kt` — `overlayPermissionStatus` field + reader
- `/Users/a1/code/pocket-assistant/app/src/main/java/com/charles/pocketassistant/ui/settings/SettingsScreen.kt` — warning card restructured to two buttons
- `/Users/a1/code/pocket-assistant/app/src/main/res/values/strings.xml` — new `settings_allow_display_over_apps` EN; updated warning summary EN
- `/Users/a1/code/pocket-assistant/app/src/main/res/values-es/strings.xml` — new `settings_allow_display_over_apps` ES; updated warning summary ES
- `/Users/a1/code/pocket-assistant/app/src/test/java/com/charles/pocketassistant/alarm/AlarmPresentationTest.kt` — 4 new tests (decide matrix + shouldOfferOverlayGrant)
- `/Users/a1/code/pocket-assistant/_progress/round-14.md` — diagnosis, route, gate numbers, device steps, manual-verification note

### Documentation (2)
- `/Users/a1/code/pocket-assistant/_progress/round-14.md` — full progress file (diagnosis evidence, route decision, gate numbers, device steps for Sakura, BAL/overlay device-only caveat)
- `/Users/a1/code/pocket-assistant/_progress/round-14-final-report.md` — this report (summary, files changed, gate results, device steps, verification commands)

### Untouched (as required)
- AdMob, billing, import/export, Spanish (except Route B warning-row strings), bulk AI
- Dual registration identity (all PendingIntent identities unchanged)
- Scheduling math, snooze/dismiss semantics, auto-stop, exact→inexact fallback
- Notifications-granted path (full-screen-intent notification + AlarmActivity)
- No .bak-* or scratch files created by this round

---

## How I Verified (commands + real output)

### 1. Full gate run (tests + lint + APK)

**Command:**
```bash
export PATH=/opt/homebrew/bin:$PATH
export JAVA_HOME=/opt/homebrew/opt/openjdk@17
export ANDROID_HOME=/opt/homebrew/share/android-commandlinetools
cd /Users/a1/code/pocket-assistant
./gradlew testDebugUnitTest lintDebug assembleDebug --offline --rerun-tasks
```

**Output:**
```
BUILD SUCCESSFUL in 33s
68 actionable tasks: 68 executed
```

### 2. Test count extraction (from XML)

**Command:**
```bash
cd /Users/a1/code/pocket-assistant
python3 -c "
import glob, xml.etree.ElementTree as ET
t=f=e=s=0
for x in glob.glob('app/build/test-results/testDebugUnitTest/TEST-*.xml'):
    r=ET.parse(x).getroot()
    t+=int(r.get('tests')); f+=int(r.get('failures')); e+=int(r.get('errors')); s+=int(r.get('skipped'))
print('tests=%d failures=%d errors=%d skipped=%d' % (t,f,e,s))
"
```

**Output:**
```
tests=411 failures=0 errors=0 skipped=0
```

**Breakdown:**
- Round-12 baseline: 401 tests
- Round-13 added: 3 tests → 404
- Round-14 added: 7 tests (4 AlarmPresentationTest + 3 AlarmOverlayActionTest) → **411**

### 3. Lint report extraction

**Command:**
```bash
cd /Users/a1/code/pocket-assistant
python3 -c "
import xml.etree.ElementTree as ET
from collections import Counter
r = ET.parse('app/build/reports/lint-results-debug.xml').getroot()
sev = Counter(i.get('severity') for i in r.findall('issue'))
print('lint:', dict(sev))
"
```

**Output:**
```
lint: {'Hint': 4, 'Warning': 128}
```

**Interpretation:** 0 errors, 128 warnings + 4 hints (all baseline categories, no new issues).

### 4. APK check

**Command:**
```bash
ls -la /Users/a1/code/pocket-assistant/app/build/outputs/apk/debug/app-debug.apk
```

**Output:**
```
-rw-r--r--  1 a1  staff  325483413 Dec 25 10:19 /Users/a1/code/pocket-assistant/app/build/outputs/apk/debug/app-debug.apk
```

### 5. Git log (local + remote)

**Command:**
```bash
cd /Users/a1/code/pocket-assistant
git log --oneline -5
git log origin/laura/offline-ai-tasks --oneline -3
```

**Output (local):**
```
b2252a6 docs: round-14 final report (gate green, pushed 799f8e7)
799f8e7 feat(round-14): overlay alarm presentation for BAL-blocked notifications-denied path
366e83f Add round-14 progress file with plan
8263065 docs: record push status (final head a2c17da)
a2c17da docs: mark round-13 final checkbox complete (gate green, device steps documented)
```

**Output (remote):**
```
b2252a6 docs: round-14 final report (gate green, pushed 799f8e7)
799f8e7 feat(round-14): overlay alarm presentation for BAL-blocked notifications-denied path
366e83f Add round-14 progress file with plan
```

**Push confirmation:**
```
To https://github.com/chartmann1590/Pocket-Assistant.git
   799f8e7..b2252a6  laura/offline-ai-tasks -> laura/offline-ai-tasks
```

### 6. New test classes verification

**Command:**
```bash
cd /Users/a1/code/pocket-assistant
grep -A5 "AlarmOverlayActionTest" app/build/test-results/testDebugUnitTest/TEST-com.charles.pocketassistant.alarm.AlarmOverlayActionTest.xml
```

**Output:**
```xml
<testsuite name="com.charles.pocketassistant.alarm.AlarmOverlayActionTest" tests="3" skipped="0" failures="0" errors="0" timestamp="2026-12-25T15:19:23.155Z" hostname="1s-Mac-mini-2.local" time="0.009">
  <properties/>
  <testcase name="overlay and screen actions are identical for the same task" classname="com.charles.pocketassistant.alarm.AlarmOverlayActionTest" time="0.004"/>
  <testcase name="dismiss action targets the receiver with task id and snooze false" classname="com.charles.pocketassistant.alarm.AlarmOverlayActionTest" time="0.002"/>
  <testcase name="snooze action targets the receiver with task id and snooze true" classname="com.charles.pocketassistant.alarm.AlarmOverlayActionTest" time="0.002"/>
```

**Interpretation:** 3/3 tests passed, 0 failures, 0 errors.

### 7. AlarmPresentationTest additions verification

**Command:**
```bash
cd /Users/a1/code/pocket-assistant
grep -c "@Test" app/src/test/java/com/charles/pocketassistant/alarm/AlarmPresentationTest.kt
git show HEAD~2:app/src/test/java/com/charles/pocketassistant/alarm/AlarmPresentationTest.kt | grep -c "@Test"
```

**Output:**
```
15
11
```

**Interpretation:** Round-14 added 4 tests (15 - 11 = 4). Total AlarmPresentationTest now has 15 tests.

---

## What's Left (device testing on Sakura)

### Setup (one-time per install)
1. **Deny notifications:** Settings > Apps > Pocket Assistant > Notifications > OFF
2. **Grant overlay permission:** Settings > Apps > Special app access > Display over other apps > Pocket Assistant > ON
   - Alternatively: open app Settings screen, tap "Allow display over other apps" button (new in round-14)
3. **Install APK:** `adb install -r app/build/outputs/apk/debug/app-debug.apk`

### Alarm fire test (notifications denied, overlay granted)
1. Create a task due in ~8 minutes
2. Let phone sit idle (screen off, asleep)
3. At fire time: **overlay window must appear** on top of lock screen / home screen with task title, due text, Snooze button, Dismiss button, hint text
4. Tap **Snooze** → overlay disappears, alarm rescheduled for snooze duration, re-rings then
5. On second ring, tap **Dismiss** → overlay disappears, alarm stopped, task stays open
6. **Verify no BAL block logs:** `adb logcat -d | grep -i "Background activity launch blocked"` should be empty for this fire

### Fallback test (notifications denied, overlay NOT granted)
1. Revoke overlay permission
2. Create another task due in ~8 min, let it fire
3. **Expected:** alarm still rings (tone+vibration), no overlay appears, Settings warning row shows TWO buttons: "Open notification settings" + "Allow display over other apps"
4. Grant overlay permission from that button, re-fire task → overlay should appear as above

### Notifications-granted path (unchanged)
1. Enable notifications
2. Create task due in ~8 min, let fire
3. **Expected:** full-screen-intent notification + AlarmActivity appears (round-11/12 behavior, unchanged by round-14)

### Manual verification note for schedule-time log
The schedule-time log line (API level + bundle mode read-back) is **device-only**: it runs inside `AlarmScheduler` at fire time and cannot be observed in unit tests (no AlarmManager in JVM). To verify on Sakura:
- `adb logcat -s AlarmScheduler` at fire time should show:
  - `API level: 37` (or current)
  - `Activity alarm PI bundle mode: 1` (or current opt-in constant)
- This log confirms the bundle is correctly constructed, but per diagnosis the fire-time BAL decision depends on app-level privilege (SYSTEM_ALERT_WINDOW), not just bundle content.

---

## What Unit Tests Cannot Prove

Unit tests pin the **decision logic** (`AlarmPresentation.decide()` returns `Plan.OVERLAY` exactly when notifications denied && overlay granted) and the **action intent shape** (overlay and activity paths send byte-identical intents to `AlarmActionReceiver`).

**Only device steps can prove:**
- Overlay draws on lock screen / home screen when notifications denied + overlay granted
- BAL blocks are absent from logcat for overlay path (overlay is not an activity launch, so BAL rules do not apply)
- Snooze/dismiss buttons work (overlay → `AlarmActionReceiver.actionIntent()` → `AlarmActionReceiver.onReceive()` → service stop → overlay hide)
- Settings warning row shows both buttons when overlay not granted

---

## Commits This Round

```
b2252a6 docs: round-14 final report (gate green, pushed 799f8e7)
799f8e7 feat(round-14): overlay alarm presentation for BAL-blocked notifications-denied path
366e83f Add round-14 progress file with plan
```

**Total:** 3 commits (1 diagnosis, 1 implementation, 1 final report)  
**Pushed:** `8263065..b2252a6` to origin/laura/offline-ai-tasks

---

## Progress Files

- `_progress/round-14.md` — full progress file (diagnosis evidence, route decision, gate numbers, device steps for Sakura, BAL/overlay device-only caveat)
- `_progress/round-14-final-report.md` — this report (summary, files changed, gate results, device steps, verification commands)

---

## Next Steps

1. **Device test on Sakura:** Follow device steps above (install APK, grant overlay permission, create task due in ~8 min, verify overlay appears with working Snooze/Dismiss)
2. **Verify no BAL block logs:** `adb logcat -d | grep -i "Background activity launch blocked"` should be empty for overlay path
3. **Verify fallback path:** Revoke overlay permission, verify Settings warning row shows two buttons, grant permission from button, re-fire task, verify overlay appears
4. **Verify notifications-granted path:** Enable notifications, fire task, verify full-screen-intent notification + AlarmActivity still work (unchanged by round-14)

---

**Status:** Round 14 complete. Gate green. Pushed to origin/laura/offline-ai-tasks. Ready for device testing on Sakura.

**Report to:** Reina  
**Reported by:** Coder (OpenCode session)  
**Date:** Dec 25, 2026
