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

        /** Notifications are disabled entirely: no notification can be
         *  delivered, so the service launches [AlarmActivity] directly. */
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
     */
    fun decide(
        notificationsEnabled: Boolean,
        channelImportance: Int,
        fullScreenAllowed: Boolean
    ): Plan = when {
        !notificationsEnabled -> Plan.DIRECT_ACTIVITY
        fullScreenAllowed -> Plan.FULL_SCREEN_NOTIFICATION
        else -> Plan.HEADS_UP_NOTIFICATION
    }

    /**
     * Whether the Settings > Alarms section should show the Round-11 warning
     * row: alarms are switched on but notifications are disabled, so the next
     * alarm would ring silently.
     */
    fun shouldShowAlarmVisibilityWarning(alarmEnabled: Boolean, notificationsEnabled: Boolean): Boolean =
        alarmEnabled && !notificationsEnabled
}