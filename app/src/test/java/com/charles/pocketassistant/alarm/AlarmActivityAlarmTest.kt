package com.charles.pocketassistant.alarm

import android.app.ActivityOptions
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import com.charles.pocketassistant.data.db.entity.TaskEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowNotificationManager
import org.robolectric.shadows.ShadowPendingIntent

/**
 * Round 12: verifies the dual AlarmManager registration introduced for the
 * notification-disabled presentation path.
 *
 * When notifications are disabled (or the alarm channel is muted), the
 * scheduler must register BOTH:
 *  - the broadcast alarm (AlarmReceiver → AlarmRingService)
 *  - an activity alarm (AlarmActivity directly, with BAL privilege)
 * at the SAME fire instant, with DISTINCT PendingIntent identities.
 *
 * When notifications are enabled, only the broadcast alarm is registered
 * (the normal notification path presents the alarm).
 *
 * cancel() must remove both.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AlarmActivityAlarmTest {

    private lateinit var context: Context
    private lateinit var alarms: ShadowAlarmManager
    private lateinit var notifManager: ShadowNotificationManager

    @Before
    fun setUp() {
        context = androidx.test.core.app.ApplicationProvider.getApplicationContext()
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarms = shadowOf(am)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notifManager = shadowOf(nm)
        // Reset to a known state: notifications enabled.
        notifManager.setNotificationsEnabled(true)
    }

    private fun makeTask(id: String, fireAt: Long): TaskEntity = TaskEntity(
        id = id,
        itemId = null,
        title = "Test alarm $id",
        details = null,
        dueAt = fireAt,
        isDone = false,
        createdAt = System.currentTimeMillis(),
        recurrence = "NONE",
    )

    private fun ShadowAlarmManager.scheduledAlarmsList(): List<ShadowAlarmManager.ScheduledAlarm> =
        scheduledAlarms

    // ------------------------------------------------------------------
    // Notifications disabled → both alarms registered at same instant.
    // ------------------------------------------------------------------

    @Test
    fun notificationsDisabled_registersBothAlarmsAtSameInstant() = runBlocking {
        notifManager.setNotificationsEnabled(false)
        val fireAt = System.currentTimeMillis() + 3_600_000L // +1 hour
        val task = makeTask("task-both", fireAt)

        AlarmScheduler.schedule(context, task)

        val scheduled = alarms.scheduledAlarmsList()
        assertTrue(
            "Expected at least 2 alarms (broadcast + activity), got ${scheduled.size}",
            scheduled.size >= 2
        )

        // Classify by PendingIntent type.
        val broadcastAlarms = scheduled.filter { shadowOf(it.operation).isBroadcast }
        val activityAlarms = scheduled.filter { shadowOf(it.operation).isActivity }

        assertEquals("Exactly one broadcast alarm", 1, broadcastAlarms.size)
        assertEquals("Exactly one activity alarm", 1, activityAlarms.size)

        // Same fire instant.
        assertEquals(
            "Both alarms must fire at the same instant",
            broadcastAlarms[0].triggerAtTime,
            activityAlarms[0].triggerAtTime
        )
        assertEquals(fireAt, broadcastAlarms[0].triggerAtTime)

        // Distinct PendingIntent identities (different request codes).
        val broadcastReqCode = shadowOf(broadcastAlarms[0].operation).requestCode
        val activityReqCode = shadowOf(activityAlarms[0].operation).requestCode
        assertTrue(
            "Request codes must differ: broadcast=$broadcastReqCode activity=$activityReqCode",
            broadcastReqCode != activityReqCode
        )

        // The activity alarm targets AlarmActivity with the right data URI.
        val activityIntent = shadowOf(activityAlarms[0].operation).savedIntent
        assertEquals(AlarmActivity::class.java.name, activityIntent.component?.className)
        assertEquals(
            AlarmScheduler.activityAlarmUri(task.id).toString(),
            activityIntent.dataString
        )
    }

    // ------------------------------------------------------------------
    // Notifications enabled → only broadcast alarm.
    // ------------------------------------------------------------------

    @Test
    fun notificationsEnabled_registersOnlyBroadcastAlarm() = runBlocking {
        notifManager.setNotificationsEnabled(true)
        val fireAt = System.currentTimeMillis() + 3_600_000L
        val task = makeTask("task-broadcast-only", fireAt)

        AlarmScheduler.schedule(context, task)

        val scheduled = alarms.scheduledAlarmsList()
        val activityAlarms = scheduled.filter { shadowOf(it.operation).isActivity }
        assertEquals(
            "No activity alarm when notifications are enabled",
            0,
            activityAlarms.size
        )
        val broadcastAlarms = scheduled.filter { shadowOf(it.operation).isBroadcast }
        assertEquals("Exactly one broadcast alarm", 1, broadcastAlarms.size)
    }

    // ------------------------------------------------------------------
    // cancel() removes both alarms.
    // ------------------------------------------------------------------

    @Test
    fun cancel_removesBothAlarms() = runBlocking {
        notifManager.setNotificationsEnabled(false)
        val fireAt = System.currentTimeMillis() + 3_600_000L
        val task = makeTask("task-cancel-both", fireAt)

        AlarmScheduler.schedule(context, task)
        assertTrue("Should have alarms before cancel", alarms.scheduledAlarmsList().isNotEmpty())

        AlarmScheduler.cancel(context, task.id)

        val remaining = alarms.scheduledAlarmsList()
        assertEquals("No alarms should remain after cancel", 0, remaining.size)
    }

    // ------------------------------------------------------------------
    // Re-schedule replaces (does not double-register) the activity alarm.
    // ------------------------------------------------------------------

    @Test
    fun reschedule_replacesNotDuplicates() = runBlocking {
        notifManager.setNotificationsEnabled(false)
        val fireAt1 = System.currentTimeMillis() + 3_600_000L
        val task = makeTask("task-reschedule", fireAt1)

        AlarmScheduler.schedule(context, task)
        val afterFirst = alarms.scheduledAlarmsList().size

        // Schedule again with a different time (same identity → replacement).
        val fireAt2 = System.currentTimeMillis() + 7_200_000L
        val task2 = task.copy(dueAt = fireAt2)
        AlarmScheduler.schedule(context, task2)

        val afterSecond = alarms.scheduledAlarmsList().size
        assertEquals(
            "Re-schedule must replace, not duplicate (was $afterFirst, now $afterSecond)",
            afterFirst,
            afterSecond
        )
    }

    // ------------------------------------------------------------------
    // Activity alarm identity helpers are distinct from all other identities.
    // ------------------------------------------------------------------

    @Test
    fun activityAlarmIdentity_isDistinctFromBroadcastAndFsi() {
        val taskId = "test-id-identity"
        val broadcastCode = AlarmScheduler.alarmRequestCode(taskId)
        val activityCode = AlarmScheduler.activityAlarmRequestCode(taskId)
        assertTrue(
            "Activity request code must differ from broadcast: $broadcastCode vs $activityCode",
            broadcastCode != activityCode
        )

        // FSI uses xor 0x7A110000; activity uses xor 0x411A0000.
        val fsiCode = taskId.hashCode() xor 0x7A110000
        assertTrue(
            "Activity request code must differ from FSI: $activityCode vs $fsiCode",
            activityCode != fsiCode
        )

        // URIs differ.
        val broadcastUri = AlarmScheduler.alarmUri(taskId).toString()
        val activityUri = AlarmScheduler.activityAlarmUri(taskId).toString()
        assertTrue(
            "Activity URI must differ from broadcast: $broadcastUri vs $activityUri",
            broadcastUri != activityUri
        )
    }

    // ------------------------------------------------------------------
    // Round 13: activityAlarmOptions() returns null below API 34.
    // ------------------------------------------------------------------

    @Test
    @Config(sdk = [33])
    fun activityAlarmOptions_returnsNullBelowApi34() {
        val options = AlarmScheduler.activityAlarmOptions()
        assertNull("Options bundle must be null below API 34", options)
    }

    // ------------------------------------------------------------------
    // Round 13: activityAlarmOptions() returns bundle with BAL opt-in on API 34+.
    // ------------------------------------------------------------------

    @Test
    @Config(sdk = [34])
    fun activityAlarmOptions_returnsBundleWithBalOptInOnApi34() {
        val options = AlarmScheduler.activityAlarmOptions()
        assertNotNull("Options bundle must not be null on API 34+", options)

        // Verify the bundle contains the BAL mode key with the correct value.
        // ActivityOptions uses "android.activity.pendingIntentCreatorBackgroundActivityStartMode" as the key.
        val mode = options!!.getInt("android.activity.pendingIntentCreatorBackgroundActivityStartMode", -1)
        assertEquals(
            "BAL mode must be MODE_BACKGROUND_ACTIVITY_START_ALLOWED",
            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED,
            mode
        )
    }

    // ------------------------------------------------------------------
    // Round 13: activity alarm PendingIntent includes options bundle on API 34+.
    // ------------------------------------------------------------------

    @Test
    @Config(sdk = [34])
    fun activityAlarmPendingIntent_includesOptionsBundleOnApi34() = runBlocking {
        notifManager.setNotificationsEnabled(false)
        val fireAt = System.currentTimeMillis() + 3_600_000L
        val task = makeTask("task-options-bundle", fireAt)

        AlarmScheduler.schedule(context, task)

        val scheduled = alarms.scheduledAlarmsList()
        val activityAlarms = scheduled.filter { shadowOf(it.operation).isActivity }
        assertEquals("Exactly one activity alarm", 1, activityAlarms.size)

        // Capture the PendingIntent and verify its intent identity.
        val activityPendingIntent = activityAlarms[0].operation
        val shadowPendingIntent = shadowOf(activityPendingIntent)
        val savedIntent = shadowPendingIntent.savedIntent

        // Verify the intent targets AlarmActivity with the correct data URI.
        assertEquals(AlarmActivity::class.java.name, savedIntent.component?.className)
        assertEquals(
            AlarmScheduler.activityAlarmUri(task.id).toString(),
            savedIntent.dataString
        )

        // Note: ShadowPendingIntent does not expose the options bundle directly.
        // The BAL opt-in is verified through activityAlarmOptions_returnsBundleWithBalOptInOnApi34()
        // which tests the helper function in isolation. This test verifies the
        // PendingIntent identity and intent shape remain correct.
    }
}
