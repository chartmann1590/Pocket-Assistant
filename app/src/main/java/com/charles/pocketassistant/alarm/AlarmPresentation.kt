package com.charles.pocketassistant.alarm

/**
 * Round 11: pure decision logic for how an alarm ring should present itself.
 *
 * Bug: when POST_NOTIFICATIONS is denied, the ring service still rings
 * (sound/vibration) but the user sees nothing — the heads-up notification
 * cannot be delivered and the full-screen intent rides on the same blocked
 * notification channel. Fix: decide up front which presentation path is
 * actually possible and, when no notification can present at all, launch
 * [AlarmActivity] directly (same intent shape as the full-screen-intent
 * PendingIntent).
 *
 * Extracted as a pure function so every combination is covered by unit tests
 * without instrumenting Android.
 */
object AlarmPresentation {

    /** Which UI path the ring service should use for a given alarm. */
    enum class Plan {
        /** Notifications work and full-screen intents are allowed: show the
         *  full-screen-intent alarm UI (the normal path on API 34+ with the
         *  USE_FULL_SCREEN_INTENT permission). */
        FULL_SCREEN_NOTIFICATION,

        /** Notifications work but full-screen intents are denied (API 34+
         *  user revocation): show the heads-up notification with
         *  Snooze/Dismiss actions. */
        HEADS_UP_NOTIFICATION,

        /** Notifications are disabled entirely but the user has granted
         *  "display over other apps" (SYSTEM_ALERT_WINDOW): show the alarm
         *  as a WindowManager overlay (Route B, round 14). The overlay needs
         *  no activity launch, so it is not subject to the Android 17
         *  background-activity-launch blocks that killed the other
         *  notification-denied paths. */
        OVERLAY,

        /** Notifications are disabled and the overlay permission is not
         *  granted: no UI can present at all, so the service launches
         *  [AlarmActivity] directly as a last resort. */
        DIRECT_ACTIVITY
    }

    /**
     * Decide the presentation plan.
     *
     * @param notificationsEnabled whether the app may post notifications at
     *   all (NotificationManagerCompat.areNotificationsEnabled() — covers
     *   both the POST_NOTIFICATIONS runtime permission on API 33+ and the
     *   user-level notification toggle on every API level).
     * @param channelImportance the alarm channel's importance. Only
     *   meaningful on API 26+; values at or above IMPORTANCE_HIGH
     *   (3) present as heads-up. minSdk 26 means channels always exist in
     *   practice, but the flag keeps the function honest about the input.
     * @param fullScreenAllowed whether the device may show the full-screen
     *   intent UI ([AlarmActivity.canShowFullScreen]).
     * @param canDrawOverlays whether the user granted "display over other
     *   apps" (SYSTEM_ALERT_WINDOW). Round 14: when notifications are denied
     *   but the overlay permission is granted, the alarm shows as a
     *   WindowManager overlay instead of relying on a blocked activity
     *   launch. Defaults to false so existing call sites keep their behavior.
     */
    fun decide(
        notificationsEnabled: Boolean,
        channelImportance: Int,
        fullScreenAllowed: Boolean,
        canDrawOverlays: Boolean = false
    ): Plan = when {
        !notificationsEnabled && canDrawOverlays -> Plan.OVERLAY
        !notificationsEnabled -> Plan.DIRECT_ACTIVITY
        fullScreenAllowed -> Plan.FULL_SCREEN_NOTIFICATION
        else -> Plan.HEADS_UP_NOTIFICATION
    }

    /**
     * Round 16: whether AlarmActivity must finish immediately instead of drawing.
     *
     * The scheduler registers a SECOND PendingIntent on every alarm that targets
     * the activity (AlarmScheduler.requiresActivityAlarm), as a last-resort
     * ring when notifications are off. When the overlay permission is also
     * granted, that second alarm is redundant — the ring service owns the
     * presentation via the overlay, and the activity drawing on top produced the
     * double-alarm bug: two presentations at once, and after the overlay's
     * snooze/dismiss the activity stayed on screen while the service stopped.
     *
     * This helper is the single source of truth for that decision, shared by the
     * activity (finish-on-entry) and available to tests. The service's own
     * decision stays with decide(): notifications on -> notification route;
     * notifications off + overlay on -> overlay; notifications off + overlay off
     * -> direct activity (this helper returns false there, so the activity is
     * the last-resort ringer and still draws).
     */
    fun shouldFinishForOverlayRoute(
        notificationsEnabled: Boolean,
        canDrawOverlays: Boolean
    ): Boolean = !notificationsEnabled && canDrawOverlays

    /**
     * Round 14: whether the Settings > Alarms warning row should offer the
     * "display over other apps" grant button in addition to the
     * notification-settings button.
     *
     * Offered exactly when notifications are denied AND the overlay
     * permission is not yet granted. When notifications already work, the
     * proven notification path is primary and the overlay route is not
     * offered.
     */
    fun shouldOfferOverlayGrant(
        notificationsEnabled: Boolean,
        canDrawOverlays: Boolean
    ): Boolean = !notificationsEnabled && !canDrawOverlays

    /**
     * Round 12: whether [AlarmScheduler] must additionally register an
     * AlarmManager **activity** PendingIntent for [AlarmActivity] at the
     * alarm's fire instant, so the presentation is delivered by the system
     * (which carries the background-activity-launch privilege) instead of
     * relying on the app launching itself from the background.
     *
     * Required exactly when no notification UI can present at all:
     * - notifications disabled entirely, or
     * - the alarm channel's importance is IMPORTANCE_NONE (user muted the
     *   channel), so the heads-up/full-screen path cannot show either.
     *
     * When notifications work (with or without full-screen intent), the
     * normal notification path presents the alarm and the activity alarm is
     * NOT needed — registering it would risk a double presentation.
     *
     * @param notificationsEnabled whether the app may post notifications.
     * @param channelImportance the alarm channel's importance
     *   (NotificationManager.IMPORTANCE_NONE == 0 means muted).
     */
    fun requiresActivityAlarm(notificationsEnabled: Boolean, channelImportance: Int): Boolean =
        !notificationsEnabled || channelImportance == android.app.NotificationManager.IMPORTANCE_NONE

    /**
     * Whether the Settings > Alarms section should show the Round-11 warning
     * row: alarms are switched on but notifications are disabled, so the next
     * alarm would ring silently.
     */
    fun shouldShowAlarmVisibilityWarning(alarmEnabled: Boolean, notificationsEnabled: Boolean): Boolean =
        alarmEnabled && !notificationsEnabled
}