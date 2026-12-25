package com.charles.pocketassistant.alarm

import org.junit.Assert.assertEquals
import org.junit.Test

class AlarmPresentationTest {

    @Test
    fun decide_notificationsDisabled_overlayGranted_overlay() {
        // Round-14: notifications off but overlay permission granted → Route B overlay.
        assertEquals(
            AlarmPresentation.Plan.OVERLAY,
            AlarmPresentation.decide(false, 3, true, canDrawOverlays = true)
        )
        assertEquals(
            AlarmPresentation.Plan.OVERLAY,
            AlarmPresentation.decide(false, 3, false, canDrawOverlays = true)
        )
        assertEquals(
            AlarmPresentation.Plan.OVERLAY,
            AlarmPresentation.decide(false, 2, true, canDrawOverlays = true)
        )
    }

    @Test
    fun shouldOfferOverlayGrant_notificationsEnabled_neverOffers() {
        // Notifications work: overlay route not offered.
        assertEquals(false, AlarmPresentation.shouldOfferOverlayGrant(true, false))
        assertEquals(false, AlarmPresentation.shouldOfferOverlayGrant(true, true))
    }

    @Test
    fun shouldOfferOverlayGrant_notificationsDisabled_overlayGranted_neverOffers() {
        // Notifications off but overlay already granted: nothing to offer.
        assertEquals(false, AlarmPresentation.shouldOfferOverlayGrant(false, true))
    }

    @Test
    fun shouldOfferOverlayGrant_notificationsDisabled_overlayDenied_offers() {
        // Notifications off and overlay not granted: offer the overlay route.
        assertEquals(true, AlarmPresentation.shouldOfferOverlayGrant(false, false))
    }

    @Test
    fun decide_notificationsEnabled_fsiAllowed_fullScreen() {
        assertEquals(
            AlarmPresentation.Plan.FULL_SCREEN_NOTIFICATION,
            AlarmPresentation.decide(true, 3, true)
        )
    }

    @Test
    fun decide_notificationsEnabled_fsiDenied_headsUp() {
        assertEquals(
            AlarmPresentation.Plan.HEADS_UP_NOTIFICATION,
            AlarmPresentation.decide(true, 3, false)
        )
    }

    @Test
    fun decide_notificationsDisabled_directActivity() {
        // Notifications off: no notification can deliver, so the service
        // must launch AlarmActivity directly.
        assertEquals(
            AlarmPresentation.Plan.DIRECT_ACTIVITY,
            AlarmPresentation.decide(false, 3, true)
        )
        assertEquals(
            AlarmPresentation.Plan.DIRECT_ACTIVITY,
            AlarmPresentation.decide(false, 3, false)
        )
        assertEquals(
            AlarmPresentation.Plan.DIRECT_ACTIVITY,
            AlarmPresentation.decide(false, 2, true)
        )
        assertEquals(
            AlarmPresentation.Plan.DIRECT_ACTIVITY,
            AlarmPresentation.decide(false, 2, false)
        )
    }

    @Test
    fun shouldShowWarning_whenAlarmsDisabled_neverShows() {
        assertEquals(false, AlarmPresentation.shouldShowAlarmVisibilityWarning(false, false))
        assertEquals(false, AlarmPresentation.shouldShowAlarmVisibilityWarning(false, true))
    }

    @Test
    fun shouldShowWarning_whenAlarmsEnabled_notificationsEnabled_neverShows() {
        assertEquals(false, AlarmPresentation.shouldShowAlarmVisibilityWarning(true, true))
    }

    @Test
    fun shouldShowWarning_whenAlarmsEnabled_notificationsDisabled_shows() {
        assertEquals(true, AlarmPresentation.shouldShowAlarmVisibilityWarning(true, false))
    }

    // ------------------------------------------------------------------
    // Round 12: requiresActivityAlarm — whether the AlarmManager activity
    // component must be registered alongside the broadcast alarm.
    // ------------------------------------------------------------------

    @Test
    fun requiresActivityAlarm_notificationsDisabled_requiredRegardlessOfFsi() {
        // Notifications off: no notification can present, so the activity
        // alarm is required no matter what full-screen intent says.
        assertEquals(true, AlarmPresentation.requiresActivityAlarm(false, 3))
        assertEquals(true, AlarmPresentation.requiresActivityAlarm(false, 2))
        assertEquals(true, AlarmPresentation.requiresActivityAlarm(false, 0))
    }

    @Test
    fun requiresActivityAlarm_notificationsEnabled_fsiAllowed_notRequired() {
        // Notifications work + FSI allowed: normal full-screen path, no
        // activity alarm needed.
        assertEquals(false, AlarmPresentation.requiresActivityAlarm(true, 3))
        assertEquals(false, AlarmPresentation.requiresActivityAlarm(true, 4))
    }

    @Test
    fun requiresActivityAlarm_notificationsEnabled_fsiDenied_notRequired() {
        // Notifications work but FSI denied: heads-up notification presents,
        // no activity alarm needed.
        assertEquals(false, AlarmPresentation.requiresActivityAlarm(true, 3))
        assertEquals(false, AlarmPresentation.requiresActivityAlarm(true, 2))
    }

    @Test
    fun requiresActivityAlarm_notificationsEnabled_channelMuted_required() {
        // Notifications enabled at app level but the alarm channel is muted
        // (IMPORTANCE_NONE == 0): no UI can present, activity alarm required.
        assertEquals(true, AlarmPresentation.requiresActivityAlarm(true, 0))
    }

    @Test
    fun requiresActivityAlarm_notificationsDisabled_channelMuted_required() {
        // Both off: required.
        assertEquals(true, AlarmPresentation.requiresActivityAlarm(false, 0))
    }
}