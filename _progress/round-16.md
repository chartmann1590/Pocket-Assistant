# Pocket Assistant Round 16 — Alarm double-presentation fix (overlay route)

**Date:** Dec 26, 2026
**Branch:** laura/offline-ai-tasks
**Head before round:** c449e28 (CI commit; round-15 work on top of 9ce8546)
**Toolchain:** export PATH=/opt/homebrew/bin:$PATH; JAVA_HOME=/opt/homebrew/opt/openjdk@17; ANDROID_HOME=/opt/homebrew/share/android-commandlinetools

---

## Device Problem (Sakura, Pixel 8 Pro, Android 17, round-15 build)

With POST_NOTIFICATIONS **denied** and SYSTEM_ALERT_WINDOW **granted**, both UIs draw at once when the alarm fires:

- The WindowManager overlay (round-14 Route B) appears — correct.
- AlarmActivity ALSO appears — drawn by the round-12 schedule-time activity alarm, which now launches successfully (round-13 BAL work + round-14 overlay grant both unblock the activity launch).
- Tapping Snooze or Dismiss on the overlay stops the ring and hides the overlay, but the AlarmActivity stays on screen with stale buttons.

**Root cause:** `AlarmScheduler.setAlarm()` registers a second, activity PendingIntent alarm whenever notifications are disabled (`requiresActivityAlarm`). That alarm targets `AlarmActivity` and fires at the same instant as the broadcast alarm. The ring service then chooses `Plan.OVERLAY` and shows the overlay — but nothing stops the activity alarm from launching `AlarmActivity`. The presentation decision is made only in the service; the activity itself has no idea the overlay route owns this ring.

**Fix:** make the presentation decision shared and fire-time-checked in BOTH places:
1. Add a shared pure function to `AlarmPresentation` that both the service and the activity call.
2. `AlarmActivity.onCreate()` must finish immediately (before any UI) when the overlay route is active (notifications denied AND overlay granted).
3. Keep the notifications-granted path unchanged.

---

## Plan

- [x] Read current code (AlarmPresentation, AlarmRingService, AlarmActivity, AlarmOverlayController, AlarmScheduler, AlarmReceiver, AlarmActionReceiver) — done
- [x] Back up files + create this progress file — done
- [x] Add shared decision helper `AlarmPresentation.shouldFinishForOverlayRoute` — pure, testable
- [x] Wire `AlarmActivity.onCreate()` to finish immediately when overlay route active
- [x] Add unit tests: decision matrix (4 new tests)
- [x] Run full gate: `./gradlew testDebugUnitTest` — BUILD SUCCESSFUL
- [x] Write gate numbers + device retest steps into this file
- [ ] Commit and push to `laura/offline-ai-tasks`

---

## Implementation

**Decision-sharing mechanism:** one new pure function in `AlarmPresentation` —

```kotlin
fun shouldFinishForOverlayRoute(
    notificationsEnabled: Boolean,
    canDrawOverlays: Boolean
): Boolean = !notificationsEnabled && canDrawOverlays
```

This is the single source of truth for the activity's self-suppression condition. It is deliberately narrow:

- **Notifications granted** → returns `false`; notification routes (full-screen / heads-up) unchanged. The activity is never even launched on this path (no activity alarm is registered), but the helper is safe there too.
- **Notifications denied + overlay granted** → returns `true`; the ring service shows the overlay (`Plan.OVERLAY`), and the activity finishes immediately so nothing double-draws and nothing lingers after the overlay's snooze/dismiss.
- **Notifications denied + overlay denied** → returns `false`; the activity remains the last-resort ringer (`Plan.DIRECT_ACTIVITY`) and still draws, per round-13/14 behavior.

The helper mirrors `decide()`'s OVERLAY condition exactly (`!notificationsEnabled && canDrawOverlays`), and a cross-check test pins that equivalence over the full permission/importance/FSI matrix (64 combinations), so the two can never silently diverge.

**Files changed:**

1. `app/src/main/java/com/charles/pocketassistant/alarm/AlarmPresentation.kt` — added `shouldFinishForOverlayRoute()` with Round-16 doc comment explaining the dual-alarm root cause and why the helper is narrow.
2. `app/src/main/java/com/charles/pocketassistant/alarm/AlarmActivity.kt` — in `onCreate()`, after the blank-taskId check and **before** `loadDueText()`/`setContent {}`, reads `NotificationManagerCompat.from(this).areNotificationsEnabled()` and `Settings.canDrawOverlays(this)`; when `AlarmPresentation.shouldFinishForOverlayRoute(...)` is true it logs and calls `finish(); return`. Added imports: `android.provider.Settings`, `androidx.core.app.NotificationManagerCompat`.
3. `app/src/test/java/com/charles/pocketassistant/alarm/AlarmPresentationTest.kt` — 4 new tests:
   - `shouldFinishForOverlayRoute_notificationsDenied_overlayGranted_finishes` (true)
   - `shouldFinishForOverlayRoute_notificationsDenied_overlayDenied_doesNotFinish` (false — last-resort route still draws)
   - `shouldFinishForOverlayRoute_notificationsEnabled_neverFinishes` (false for both overlay states)
   - `shouldFinishForOverlayRoute_matchesOverlayPlan_exactlyWhenDecideSaysOverlay` — exhaustive cross-check: activity finishes **exactly** when `decide()` returns `Plan.OVERLAY`, across notifications × overlay × channel importance × FSI-allowed (64 combos).

**Untouched (by design):** `AlarmRingService` (its OVERLAY branch already calls `AlarmOverlayController.show`; `stopRinging()` already calls `hide`), `AlarmScheduler` (dual registration stays — the activity alarm still fires, the activity just self-suppresses), `AlarmOverlayController`, `AlarmActionReceiver`, billing, import/export, and the notifications-granted path.

**Backup files:** `AlarmPresentation.kt.bak-20261226`, `AlarmActivity.kt.bak-20261226`, `AlarmRingService.kt.bak-20261226`, `AlarmPresentationTest.kt.bak-20261226`, `_progress/round-14.md.bak-20261226` (untracked, not committed).

## Gate Numbers

Command: `./gradlew testDebugUnitTest` (toolchain per header above)

- **Result:** BUILD SUCCESSFUL in 57s (39 actionable tasks: 14 executed, 25 up-to-date)
- **testDebugUnitTest totals (parsed from XML results):** `tests=415 failures=0 errors=0 skipped=0`
- Baseline was 411 → **+4 new tests** (the four `shouldFinishForOverlayRoute` tests above), all passing.
- Verified the 4 new testcases appear in `TEST-com.charles.pocketassistant.alarm.AlarmPresentationTest.xml`.

## Device Retest Steps for Sakura

Build/install the round-16 debug APK on the Pixel 8 Pro (Android 17).

**Setup A — the fixed bug (notifications DENIED, overlay GRANTED):**

1. Settings → Apps → Pocket Assistant → Notifications: **Off**.
2. Settings → Apps → Special app access → Display over other apps → Pocket Assistant: **Allowed**.
3. Create a task with an alarm ~1 minute out.
4. Wait for it to fire (screen locked is fine).

   **Expected:** ONLY the round-14 overlay appears (task title + Snooze/Dismiss). AlarmActivity never appears — no double UI, no activity behind the overlay.
5. Tap **Snooze** on the overlay.

   **Expected:** overlay disappears, ring stops, nothing remains on screen (no alarm activity left over). Alarm re-fires at the snooze time; on re-fire only the overlay appears again.
6. Let it fire again and tap **Dismiss**.

   **Expected:** overlay disappears, ring stops, screen clean; task not marked done; no next occurrence left armed unless the task recurs.

**Setup B — notifications-granted path (regression check, unchanged behavior):**

1. Notifications: **On**; overlay permission state irrelevant.
2. Fire an alarm.

   **Expected:** full-screen notification / heads-up notification as before (round-14 behavior); no overlay; alarm actions work from the notification.

**Setup C — last-resort path (notifications DENIED, overlay DENIED, unchanged):**

1. Notifications: **Off**; Display over other apps: **Not allowed** for Pocket Assistant.
2. Fire an alarm.

   **Expected:** sound plays and the alarm activity draws as the last-resort ringer (round-13/14 behavior); Settings → Alarms warning row still explains the situation and offers the overlay-grant button.

## Progress Log

- **Dec 26, 2026:** Session started. Read all alarm-path code, confirmed root cause (dual alarm registration + activity unaware of overlay route). Backed up 5 files, created this progress file.
- **Dec 26, 2026:** Added `AlarmPresentation.shouldFinishForOverlayRoute()` (pure shared helper). Wired `AlarmActivity.onCreate()` to finish before drawing on the overlay route (notifications denied + overlay granted). Added 4 unit tests incl. 64-combo cross-check against `decide()`. Gate: `./gradlew testDebugUnitTest` BUILD SUCCESSFUL, 415 tests / 0 failures / 0 errors / 0 skipped (baseline 411 + 4 new).