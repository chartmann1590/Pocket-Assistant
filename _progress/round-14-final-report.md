# Round 14 Final Report — Overlay Alarm Presentation (BAL Fix)

**Date:** Dec 25, 2026  
**Agent:** Coder (OpenCode session)  
**Branch:** laura/offline-ai-tasks  
**Final commit:** 799f8e7  
**Status:** ✅ COMPLETE, GATE GREEN, PUSHED

---

## Problem Solved

**Round 13 failure:** With notifications denied on Sakura (Pixel 8 Pro, Android 17), both AlarmManager-delivered activity PendingIntent AND direct service launch were BAL-blocked. Alarm rang with tone+vibration but no visible screen, no Snooze/Dismiss buttons. User could not interact with the alarm.

**Root cause (diagnosis in PART 1):** Creator opt-in (ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED) is necessary but NOT sufficient. At fire time the system evaluates a privilege chain: creator leg + sender leg. Both legs failed because the app lacked an app-level BAL privilege. SYSTEM_ALERT_WINDOW (user-grantable) grants that privilege, but the primary fix is an overlay window (not an activity launch).

**Solution:** Route B — WindowManager overlay (TYPE_APPLICATION_OVERLAY) shown only when notifications denied AND overlay permission granted. Overlay renders task title, due text, Snooze/Dismiss buttons wired to same AlarmActionReceiver as AlarmActivity (byte-identical intents). Settings warning row extended with "Allow display over other apps" button.

---

## What Shipped

### Code (13 files)
1. **AlarmOverlayController.kt** (NEW) — programmatic overlay window controller, show/hide/act, TYPE_APPLICATION_OVERLAY, FLAG_NOT_TOUCH_MODAL|FLAG_WATCH_OUTSIDE_TOUCH|FLAG_LAYOUT_NO_LIMITS, semi-transparent black background, renders title + due text + Snooze/Dismiss buttons + hint
2. **AlarmPresentation.kt** — 4th param `canDrawOverlays` to `decide()`, new `Plan.OVERLAY` when `!notificationsEnabled && canDrawOverlays`, pure fn `shouldOfferOverlayGrant()` for Settings row
3. **AlarmRingService.kt** — compute `canDrawOverlays`, pass 4th arg to `decide()`, `when(plan)` → OVERLAY shows overlay, DIRECT_ACTIVITY keeps existing try/catch, `AlarmOverlayController.hide()` in `stopRinging()`
4. **AlarmActionReceiver.kt** — companion `actionIntent()` shared helper (used by both AlarmActivity and overlay)
5. **AlarmActivity.kt** — `act()` refactored to use shared helper
6. **AndroidManifest.xml** — `SYSTEM_ALERT_WINDOW` permission added
7. **ViewModels.kt** — `overlayPermissionStatus` field + `readOverlayPermissionStatus()` reader wired into both state builds
8. **SettingsScreen.kt** — warning card restructured to Column with two Buttons: notification-settings + overlay-permission (shown when `shouldOfferOverlayGrant`)
9. **values/strings.xml** — new `settings_allow_display_over_apps` EN; updated `settings_alarm_notifications_warning_summary` EN
10. **values-es/strings.xml** — new `settings_allow_display_over_apps` ES; updated `settings_alarm_notifications_warning_summary` ES
11. **AlarmPresentationTest.kt** — 4 new tests: `decide_notificationsDisabled_overlayGranted_overlay`, `shouldOfferOverlayGrant` ×3
12. **AlarmOverlayActionTest.kt** (NEW) — 3 Robolectric tests pinning shared actionIntent shape (component, extras, snooze/dismiss byte-identical)
13. **_progress/round-14.md** — diagnosis evidence, route + why, gate numbers, device steps for Sakura, manual-verification note, BAL/overlay device-only caveat

### Untouched (as required)
- AdMob, billing, import/export, Spanish (except Route B warning-row strings), bulk AI
- Dual registration identity (all PendingIntent identities unchanged)
- Scheduling math, snooze/dismiss semantics, auto-stop, exact→inexact fallback
- Notifications-granted path (full-screen-intent notification + AlarmActivity)

---

## Gate Results

**Full gate command:** `./gradlew testDebugUnitTest lintDebug assembleDebug --offline --rerun-tasks`  
**Result:** BUILD SUCCESSFUL (68 actionable tasks: 68 executed)

- **Tests:** 411 total, 0 failures, 0 errors, 0 skipped
  - Round-12 baseline: 401 tests
  - Round-13 added: 3 tests → 404
  - Round-14 added: 7 tests (4 AlarmPresentationTest + 3 AlarmOverlayActionTest) → **411**
- **Lint:** 0 errors, 128 warnings, 4 hints (all baseline categories, no new issues)
- **APK:** `app/build/outputs/apk/debug/app-debug.apk` (325,483,413 bytes, built Dec 25 10:19)

### New test classes
- **AlarmOverlayActionTest** (3 tests, Robolectric sdk=34): verifies `AlarmActionReceiver.actionIntent()` shared helper produces identical intents for overlay and activity paths (same component, same extras, snooze boolean is only differing field)
- **AlarmPresentationTest** additions (4 tests): decide() matrix with 4-arg signature, `shouldOfferOverlayGrant()` pure fn

---

## Device Steps for Sakura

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

---

## What Unit Tests Cannot Prove

Unit tests pin the **decision logic** (`AlarmPresentation.decide()` returns `Plan.OVERLAY` exactly when notifications denied && overlay granted) and the **action intent shape** (overlay and activity paths send byte-identical intents to `AlarmActionReceiver`).

**Only device steps can prove:**
- Overlay draws on lock screen / home screen when notifications denied + overlay granted
- BAL blocks are absent from logcat for overlay path (overlay is not an activity launch, so BAL rules do not apply)
- Snooze/dismiss buttons work (overlay → `AlarmActionReceiver.actionIntent()` → `AlarmActionReceiver.onReceive()` → service stop → overlay hide)
- Settings warning row shows both buttons when overlay not granted
- Schedule-time log line (API level + bundle mode read-back) runs inside `AlarmScheduler` at fire time (device-only, cannot be observed in JVM)

---

## Commits

```
799f8e7 feat(round-14): overlay alarm presentation for BAL-blocked notifications-denied path
366e83f Add round-14 progress file with plan
8263065 docs: record push status (final head a2c17da)
```

**Pushed:** `8263065..799f8e7  laura/offline-ai-tasks -> laura/offline-ai-tasks`

---

## Verification Commands

```bash
# Check gate results
cd /Users/a1/code/pocket-assistant
python3 -c "
import glob, xml.etree.ElementTree as ET
from collections import Counter
t=f=e=s=0
for x in glob.glob('app/build/test-results/testDebugUnitTest/TEST-*.xml'):
    r=ET.parse(x).getroot()
    t+=int(r.get('tests')); f+=int(r.get('failures')); e+=int(r.get('errors')); s+=int(r.get('skipped'))
print('tests=%d failures=%d errors=%d skipped=%d' % (t,f,e,s))
r = ET.parse('app/build/reports/lint-results-debug.xml').getroot()
sev = Counter(i.get('severity') for i in r.findall('issue'))
print('lint:', dict(sev))
"

# Check APK
ls -la app/build/outputs/apk/debug/app-debug.apk

# Check commit
git log --oneline -3

# Check remote
git log origin/laura/offline-ai-tasks --oneline -3
```

---

## Progress File

Full progress log, diagnosis evidence, route decision, gate numbers, device steps, and manual-verification note: `_progress/round-14.md`

---

**Status:** Round 14 complete. Gate green. Pushed to origin/laura/offline-ai-tasks. Ready for device testing on Sakura.
