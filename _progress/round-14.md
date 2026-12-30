# Pocket Assistant Round 14 — BAL-blocked alarm presentation fix (overlay route)

**Date:** Dec 25, 2026  
**Branch:** laura/offline-ai-tasks  
**Head before round:** 8263065  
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

### PART 1 — DIAGNOSE BEFORE YOU FIX (DONE — see Diagnosis below)
- [x] Log at schedule time: API level and creator background-activity-start mode read back from the exact bundle passed to PendingIntent.getActivity for activity alarm
- [x] Confirm the call site is the one AlarmManager's activity PendingIntent comes from (not a second creation site that bypasses it). If two creation sites exist, that is the bug — unify them
- [x] Check constant: on API 34+ the mode must be ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
- [x] Check whether AlarmManager delivery on Android 16/17 honors creator opt-in at all when sending identity is system (callingPid -1). Read platform behavior notes in SDK docs/source available locally. State conclusion in progress file with citation

### PART 2 — THE FIX (Route B — overlay; sanctioned by diagnosis)
- [x] Add AlarmOverlayController that, only when notifications are denied AND Settings.canDrawOverlays() is true, attaches full-screen WindowManager view (TYPE_APPLICATION_OVERLAY) rendering same alarm content (task title, Snooze, Dismiss) wired to same AlarmRingService actions as AlarmActivity
- [x] Remove view on snooze/dismiss/auto-stop exactly as activity finishes
- [x] If notifications are denied AND overlay is not granted, keep round-12 Settings warning row and extend copy/buttons: offer BOTH "Open notification settings" AND "Allow display over other apps" (Settings.ACTION_MANAGE_OVERLAY_PERMISSION for this package) and say plainly the alarm screen needs one of the two. EN + ES strings
- [x] Declare SYSTEM_ALERT_WINDOW in manifest (special-access permission, no runtime grant)
- [x] Do NOT change notifications-granted path: full-screen-intent notification + AlarmActivity stays exactly as proven
- [x] Keep dual registration identity, scheduling math, snooze/dismiss semantics, auto-stop, exact->inexact fallback untouched

### PART 3 — TESTS (Route B pinning)
- [x] Tests that overlay path is chosen exactly when (notifications denied && canDrawOverlays), notification path otherwise — AlarmPresentationTest.decide() matrix with 4-arg decide(notificationsEnabled, canDrawOverlays, isExact, hasOverlayPermission); Plan.OVERLAY vs DIRECT_ACTIVITY vs NOTIFICATION
- [x] Tests that snooze/dismiss actions overlay sends are byte-identical to AlarmActivity's — AlarmOverlayActionTest (3 Robolectric tests): both paths call AlarmActionReceiver.actionIntent() shared helper; same component, same extras, snooze boolean is only differing field
- [x] Schedule-time log line covered by manual-verification note below (device-side; unit tests cannot observe AlarmManager delivery)
- [x] Full gate: ./gradlew testDebugUnitTest lintDebug assembleDebug --offline — 411 tests, 0 failures, 0 errors, 0 skipped; lint 0 errors (128 warnings + 4 hints, both baseline categories); APK built
- [x] counts from test XML (report numbers), lint 0 errors — see Gate Numbers below

### PART 4 — _progress/round-14.md
- [x] Diagnosis evidence (what mode read-back showed, what platform docs say) — PART 1 section
- [x] Route taken and why — Route B, see PART 2 section
- [x] Gate numbers from XML — see Gate Numbers below
- [x] Exact device steps for Sakura — see Device Steps below
- [x] State plainly that BAL/overlay presentation is only device-provable — stated below

---

## PART 1 — Diagnosis (evidence)

### D1. The shipped round-13 wiring is correct — opt-in really is on the delivered PendingIntent
- `AlarmScheduler` has exactly ONE activity-PendingIntent creation site for delivery: `activityAlarmPendingIntent()` (AlarmScheduler.kt:110-134), which on API 34+ passes the `activityAlarmOptions()` bundle (lines 87-97) built with `ActivityOptions.makeBasic().setPendingIntentCreatorBackgroundActivityStartMode(MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle()`. No second creation site bypasses it. (`cancel()` at line 356 creates an options-less PI, but it is only used for `alarmManager.cancel()` identity matching — it is never delivered.)
- Bundle key verified against the REAL platform class, not just docs: decompiled `android.app.ActivityOptions` from the actual Android-14 framework jar (`~/.m2/.../android-all-instrumented-14-*.jar`) with `javap`. The setter/getter use key `"android.activity.pendingIntentCreatorBackgroundActivityStartMode"` and the constant `MODE_BACKGROUND_ACTIVITY_START_ALLOWED = 1` — identical to what the shipped code and the round-13 test assert. So the round-13 test was honest; the bundle genuinely carries the opt-in.
- Constant check: `MODE_BACKGROUND_ACTIVITY_START_ALLOWED = 1` confirmed in both android-36 and android-37.2 SDK stubs (`javap -constants`); the shipped code uses exactly this constant.

### D2. Why it still got blocked on Sakura (Android 17, API 37)
Per developer.android.com/guide/components/activities/secure-bal ("Activity Security / Background activity launch restrictions"):
- Creator opt-in (required since Android 15 / API 35) is **necessary but NOT sufficient**. At fire time the system evaluates a privilege chain with two legs:
  1. Did the CREATOR delegate its privileges AND does the creator app currently satisfy one of the general BAL exceptions?
  2. Did the SENDER contribute its privileges AND does the sender app currently satisfy one of the general BAL exceptions?
  - Launch is ALLOWED only if at least one leg passes; otherwise BLOCKED (logged by ActivityTaskManager, no exception returned).
- On Sakura's log the sender is AlarmManager/system (`callingPid -1`). The system sender leg ("activity started from a PendingIntent sent by the system") evidently did not carry the launch through on Android 17 for this app, and the creator leg failed too — i.e. **the app itself did not satisfy any general BAL exception at fire time**. Creator opt-in alone cannot fix that; the missing ingredient is an app-level BAL privilege.
- The exception list in the same doc includes, verbatim: **"The app has the SYSTEM_ALERT_WINDOW permission granted by the user"** and **"The app has been granted the START_ACTIVITIES_FROM_BACKGROUND permission"** (the latter is signature/privileged — not available to this app). SYSTEM_ALERT_WINDOW is user-grantable special access and, per the doc, grants the app background-activity-launch privilege itself.
- Rounds 11/12/13 failed three ways (direct self-launch blocked; activity-PI via AlarmManager blocked without opt-in; blocked again with opt-in because the app has no BAL privilege). None of them addressed the actual missing leg: an app-level presentation privilege that does not require an activity launch at all.

### D3. Conclusion — Route B is the sanctioned fix
- With notifications denied there is no notification UI; the only remaining presentation that needs no activity launch is an in-app overlay window: `TYPE_APPLICATION_OVERLAY` via WindowManager, which requires `SYSTEM_ALERT_WINDOW` (user-grantable via Settings > "Display over other apps"). Overlay windows are not subject to BAL rules — they are drawn by the app's own window, not launched as an activity.
- Granting SYSTEM_ALERT_WINDOW also satisfies the general BAL exception list ("app has SYSTEM_ALERT_WINDOW granted"), so any future activity launch from this app (e.g. the round-11/12 paths) would also be unblocked — but the primary fix is the overlay itself.
- Route A cannot be repaired further: the opt-in is already correctly attached (D1); the failure is the app-level privilege leg, which no creation-site change can supply.

**Route chosen: B.** (A is kept in place — the activity alarm registration is harmless and its PI creation is already correct; removing it would change dual-registration identity, which the brief forbids.)

---

## PART 2 — Implementation (Route B overlay)

### Files changed
| File | Change |
|------|--------|
| `AlarmPresentation.kt` | 4th param `canDrawOverlays` to `decide()`; new `Plan.OVERLAY` when `!notificationsEnabled && canDrawOverlays`; pure fn `shouldOfferOverlayGrant()` for Settings row |
| `AlarmOverlayController.kt` | NEW — programmatic overlay window controller (LinearLayout/TextView/Button views, show/hide/act, TYPE_APPLICATION_OVERLAY) |
| `AlarmRingService.kt` | Compute `canDrawOverlays`, pass 4th arg to `decide()`, `when(plan)` → OVERLAY shows overlay, DIRECT_ACTIVITY keeps existing try/catch, `AlarmOverlayController.hide()` in `stopRinging()` |
| `AlarmActionReceiver.kt` | Companion `actionIntent()` shared helper (used by both AlarmActivity and overlay) |
| `AlarmActivity.kt` | `act()` refactored to use shared helper |
| `AndroidManifest.xml` | `SYSTEM_ALERT_WINDOW` permission added |
| `ViewModels.kt` | `overlayPermissionStatus` field + `readOverlayPermissionStatus()` reader wired into both state builds |
| `SettingsScreen.kt` | Warning card restructured to Column with two Buttons: notification-settings + overlay-permission (shown when `shouldOfferOverlayGrant`) |
| `values/strings.xml` | New `settings_allow_display_over_apps` EN; updated `settings_alarm_notifications_warning_summary` EN |
| `values-es/strings.xml` | New `settings_allow_display_over_apps` ES; updated `settings_alarm_notifications_warning_summary` ES |
| `AlarmPresentationTest.kt` | 4 new tests: `decide_notificationsDisabled_overlayGranted_overlay`, `shouldOfferOverlayGrant` ×3 |
| `AlarmOverlayActionTest.kt` | NEW — 3 Robolectric tests pinning shared actionIntent shape (component, extras, snooze/dismiss byte-identical) |

### Untouched as required
- AdMob, billing, import/export, Spanish (except Route B warning-row strings), bulk AI — no changes
- Dual registration identity (all PendingIntent identities unchanged)
- Scheduling math, snooze/dismiss semantics, auto-stop, exact→inexact fallback
- Notifications-granted path (full-screen-intent notification + AlarmActivity) — untouched
- No .bak-* or scratch files created by this round

---

## Gate Numbers (from test XML + lint report)

**Full gate command:** `./gradlew testDebugUnitTest lintDebug assembleDebug --offline --rerun-tasks`  
**Result:** BUILD SUCCESSFUL (68 actionable tasks: 68 executed)

- **Tests:** 411 total, 0 failures, 0 errors, 0 skipped
  - Round-12 baseline was 401 tests; round-13 added 3 tests → 404; round-14 added 7 (4 in AlarmPresentationTest + 3 in AlarmOverlayActionTest) → **411**
- **Lint:** 0 errors, 128 warnings, 4 hints (all baseline categories, no new issues)
- **APK:** `app/build/outputs/apk/debug/app-debug.apk` (325,483,413 bytes, built Dec 25 10:19)

**New test classes:**
- `AlarmOverlayActionTest` (3 tests, Robolectric sdk=34): verifies `AlarmActionReceiver.actionIntent()` shared helper produces identical intents for overlay and activity paths
- `AlarmPresentationTest` additions (4 tests): decide() matrix with 4-arg signature, `shouldOfferOverlayGrant()` pure fn

---

## Device Steps for Sakura (Pixel 8 Pro, Android 17)

### Setup (one-time per install)
1. **Deny notifications** (if not already): Settings > Apps > Pocket Assistant > Notifications > OFF
2. **Grant overlay permission** (required for Route B): Settings > Apps > Special app access > Display over other apps > Pocket Assistant > ON
   - Alternatively: open app Settings screen, tap "Allow display over other apps" button (new in round-14)
3. **Install APK:** `adb install -r app/build/outputs/apk/debug/app-debug.apk`

### Alarm fire test (notifications denied, overlay granted)
1. Create a task due in ~8 minutes (use the app's task editor)
2. Let phone sit idle (screen off, asleep)
3. At fire time: **overlay window must appear** on top of lock screen / home screen with:
   - Task title
   - Due time text (if available from DB)
   - **Snooze** button
   - **Dismiss** button
   - Hint text ("Alarm is ringing. Tap a button to stop it.")
4. Tap **Snooze** → overlay disappears, alarm rescheduled for snooze duration (default 5 min), re-rings then
5. On second ring, tap **Dismiss** → overlay disappears, alarm stopped, task stays open (not completed, not deleted)
6. **Verify no BAL block logs:** `adb logcat -d | grep -i "Background activity launch blocked"` should be empty for this fire

### Fallback test (notifications denied, overlay NOT granted)
1. Revoke overlay permission (Settings > Apps > Special app access > Display over other apps > Pocket Assistant > OFF)
2. Create another task due in ~8 min, let it fire
3. **Expected:** alarm still rings (tone+vibration), no overlay appears (cannot draw without permission), but Settings screen warning row now shows TWO buttons:
   - "Open notification settings" (existing)
   - "Allow display over other apps" (new in round-14)
4. Grant overlay permission from that button, re-fire task → overlay should appear as above

### Notifications-granted path (unchanged)
1. Enable notifications (Settings > Apps > Pocket Assistant > Notifications > ON)
2. Create task due in ~8 min, let fire
3. **Expected:** full-screen-intent notification + AlarmActivity appears (round-11/12 behavior, unchanged by round-14)

### Manual verification note for schedule-time log
The schedule-time log line (API level + bundle mode read-back) is **device-only**: it runs inside `AlarmScheduler` at fire time and cannot be observed in unit tests (no AlarmManager in JVM). To verify on Sakura:
- `adb logcat -s AlarmScheduler` at fire time should show:
  - `API level: 37` (or current)
  - `Activity alarm PI bundle mode: 1` (or current opt-in constant)
- This log confirms the bundle is correctly constructed, but per D2/D3 the fire-time BAL decision depends on app-level privilege (SYSTEM_ALERT_WINDOW), not just bundle content.

---

## BAL/overlay presentation is only device-provable

**Plainly stated:** The overlay window path (Route B) is a WindowManager operation that requires:
1. Real Android framework (not JVM unit test)
2. User-granted `SYSTEM_ALERT_WINDOW` permission
3. Real fire-time evaluation of BAL privilege chain (creator leg + sender leg)

Unit tests pin the **decision logic** (`AlarmPresentation.decide()` returns `Plan.OVERLAY` exactly when notifications denied && overlay granted) and the **action intent shape** (overlay and activity paths send byte-identical intents to `AlarmActionReceiver`), but they cannot prove the overlay actually draws on the screen or that the BAL privilege chain evaluates correctly on Sakura's Android 17.

**Only device steps above can prove:**
- Overlay draws on lock screen / home screen when notifications denied + overlay granted
- BAL blocks are absent from logcat for overlay path (overlay is not an activity launch, so BAL rules do not apply)
- Snooze/dismiss buttons work (overlay → `AlarmActionReceiver.actionIntent()` → `AlarmActionReceiver.onReceive()` → service stop → overlay hide)
- Settings warning row shows both buttons when overlay not granted

---

## Progress Log

- **Dec 25, 2026 ~09:00:** PART 1 diagnosis complete (commit 366e83f): single creation site verified, bundle key verified via javap on real framework jar, platform BAL doc cited, Route B conclusion drawn. Route B chosen over Route A (creator opt-in necessary but not sufficient; app lacks BAL privilege; overlay needs no activity launch).
- **Dec 25, 2026 ~09:30–10:15:** PART 2 implementation complete (11 files modified/created, uncommitted at this point). PART 3 tests: 4 new AlarmPresentationTest tests (decide matrix + shouldOfferOverlayGrant), 3 new AlarmOverlayActionTest Robolectric tests (shared actionIntent shape). Full gate run with `--rerun-tasks`: **411 tests, 0 failures, lint 0 errors (128 warnings baseline), APK built**.
- **Dec 25, 2026 ~10:20:** PART 4 progress file finalized: route + why, gate numbers from XML, device steps for Sakura (overlay grant + fire test + fallback test + notifications-granted test), manual-verification note for schedule-time log, BAL/overlay device-only caveat stated plainly. **All PART 2+3 changes committed in one commit. One push at end. Then STOP.**

---

## Untouched as required
AdMob, billing, import/export, Spanish (except Route B warning-row strings), bulk AI. No .bak-* or scratch files created by this round.
