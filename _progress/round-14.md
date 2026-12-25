# Pocket Assistant Round 14 — BAL-blocked alarm presentation fix

**Date:** Dec 25, 2026  
**Branch:** laura/offline-ai-tasks  
**Head:** 8263065  
**Toolchain:** export PATH=/opt/homebrew/bin:$PATH; JAVA_HOME=/opt/homebrew/opt/openjdk@17; ANDROID_HOME=/opt/homebrew/share/android-commandlinetools

---

## Device Problem (Sakura, Pixel 8 Pro, Android 17, round-13 build 8263065)

Round 13's creator opt-in did NOT work on real fire path. Alarm fired on time, tone+vibration started, but BOTH presentation attempts were BAL-blocked and no AlarmActivity appeared:
- 07:40:00.023 ActivityTaskManager: "Background activity launch blocked! goo.gle/android-bal" callingPid -1, START dat=pocketalarm://activity/... — AlarmManager delivering activity PendingIntent WITH ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
- 07:40:00.184: second BAL block for AlarmRingService direct launch (dat=pocketalarm://alarm/...), callingPid = app pid
- Settings warning row renders correctly and copy is honest

**User outcome unchanged:** with notifications denied, alarm rings with no screen and no Snooze/Dismiss. Rounds 11, 12, 13 all failed this leg three different ways. Do not repeat any of them.

---

## Round 14 Task List

### PART 1 — DIAGNOSE BEFORE YOU FIX
- [ ] Log at schedule time: API level and creator background-activity-start mode read back from the exact bundle passed to PendingIntent.getActivity for activity alarm
- [ ] Confirm the call site is the one AlarmManager's activity PendingIntent comes from (not a second creation site that bypasses it). If two creation sites exist, that is the bug — unify them
- [ ] Check constant: on API 34+ the mode must be ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
- [ ] Check whether AlarmManager delivery on Android 16/17 honors creator opt-in at all when sending identity is system (callingPid -1). Read platform behavior notes in SDK docs/source available locally. State conclusion in progress file with citation

### PART 2 — THE FIX (whichever route diagnosis proves is sanctioned)
**Route A (preferred if diagnosis says opt-in was missing/wrong somewhere):** fix creation so AlarmManager-delivered activity PendingIntent genuinely carries creator opt-in, with schedule-time log proving mode on device

**Route B (if creator opt-in demonstrably cannot survive AlarmManager delivery on this Android version):**
- [ ] Add AlarmOverlayController that, only when notifications are denied AND Settings.canDrawOverlays() is true, attaches full-screen WindowManager view (TYPE_APPLICATION_OVERLAY) rendering same alarm content (task title, Snooze, Dismiss) wired to same AlarmRingService actions as AlarmActivity
- [ ] Remove view on snooze/dismiss/auto-stop exactly as activity finishes
- [ ] If notifications are denied AND overlay is not granted, keep round-12 Settings warning row and extend copy/buttons: offer BOTH "Open notification settings" AND "Allow display over other apps" (Settings.ACTION_MANAGE_OVERLAY_PERMISSION for this package) and say plainly the alarm screen needs one of the two. EN + ES strings
- [ ] Declare SYSTEM_ALERT_WINDOW in manifest (special-access permission, no runtime grant)
- [ ] Do NOT change notifications-granted path: full-screen-intent notification + AlarmActivity stays exactly as proven
- [ ] Keep dual registration identity, scheduling math, snooze/dismiss semantics, auto-stop, exact->inexact fallback untouched

### PART 3 — TESTS
- [ ] Pin the mechanism you shipped:
  - Route A: Robolectric test at sdk=34 asserting production helper's bundle read-back mode AND that AlarmScheduler's activity PendingIntent is created through that helper (no bypass site)
  - Route B: tests that overlay path is chosen exactly when (notifications denied && canDrawOverlays), notification path otherwise, and snooze/dismiss actions overlay sends are byte-identical to AlarmActivity's
- [ ] Schedule-time log line must be covered by a test or clear manual-verification note in progress file
- [ ] Full gate: ./gradlew testDebugUnitTest lintDebug assembleDebug --offline, counts from test XML (report numbers), lint 0 errors

### PART 4 — _progress/round-14.md
- [ ] Diagnosis evidence (what mode read-back showed, what platform docs say)
- [ ] Route taken and why
- [ ] Gate numbers from XML
- [ ] Exact device steps for Sakura: notifications denied -> (Route B only: grant overlay from Settings row) -> task due in ~8 min -> phone asleep -> at fire time alarm screen/overlay is visible with working Snooze -> re-ring in 5 min -> Dismiss leaves task open
- [ ] State plainly that BAL/overlay presentation is only device-provable

---

## Untouched as required
AdMob, billing, import/export, Spanish (except Part 2 warning-row strings if Route B), bulk AI. No .bak-* or scratch files.

---

## Progress Log
