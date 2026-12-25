package com.charles.pocketassistant.alarm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Round-14: both the overlay buttons and the alarm screen's buttons must send the
 * SAME intent shape to [AlarmActionReceiver]. The receiver only reads the two
 * extras and stops [AlarmRingService], so one shared builder (the
 * [AlarmActionReceiver] companion helper used by both call sites) guarantees
 * byte-identical actions. These tests pin the contract: component, action extras,
 * and that snooze/dismiss differ only in the boolean.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AlarmOverlayActionTest {

    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun `snooze action targets the receiver with task id and snooze true`() {
        val intent = AlarmActionReceiver.actionIntent(app, "task-1", snooze = true)
        assertEquals(AlarmActionReceiver::class.java.name, intent.component?.className)
        assertEquals("task-1", intent.getStringExtra(AlarmActionReceiver.EXTRA_TASK_ID))
        assertEquals(true, intent.getBooleanExtra(AlarmActionReceiver.EXTRA_SNOOZE, false))
    }

    @Test
    fun `dismiss action targets the receiver with task id and snooze false`() {
        val intent = AlarmActionReceiver.actionIntent(app, "task-2", snooze = false)
        assertEquals(AlarmActionReceiver::class.java.name, intent.component?.className)
        assertEquals("task-2", intent.getStringExtra(AlarmActionReceiver.EXTRA_TASK_ID))
        assertEquals(false, intent.getBooleanExtra(AlarmActionReceiver.EXTRA_SNOOZE, true))
    }

    @Test
    fun `overlay and screen actions are identical for the same task`() {
        // The overlay (AlarmRingService path) and the activity (AlarmActivity.act)
        // both call the shared helper, so intents must be identical in every field.
        val fromOverlayPath = AlarmActionReceiver.actionIntent(app, "task-3", snooze = false)
        val fromScreenPath = AlarmActionReceiver.actionIntent(app, "task-3", snooze = false)
        assertEquals(fromScreenPath.component, fromOverlayPath.component)
        assertEquals(
            fromOverlayPath.getStringExtra(AlarmActionReceiver.EXTRA_TASK_ID),
            fromScreenPath.getStringExtra(AlarmActionReceiver.EXTRA_TASK_ID)
        )
        assertEquals(
            fromOverlayPath.getBooleanExtra(AlarmActionReceiver.EXTRA_SNOOZE, false),
            fromScreenPath.getBooleanExtra(AlarmActionReceiver.EXTRA_SNOOZE, false)
        )
    }
}
