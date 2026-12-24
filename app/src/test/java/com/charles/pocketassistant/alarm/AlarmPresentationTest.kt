package com.charles.pocketassistant.alarm

import org.junit.Assert.assertEquals
import org.junit.Test

class AlarmPresentationTest {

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
}