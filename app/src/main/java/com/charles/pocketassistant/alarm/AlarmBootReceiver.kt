package com.charles.pocketassistant.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Round 3: reschedules every open task alarm after events that can invalidate
 * AlarmManager state or the wall-clock mapping:
 *
 * - `BOOT_COMPLETED` — alarms do not survive reboot. (Round-3b defect 9:
 *   LOCKED_BOOT_COMPLETED removed; not granted to non-system apps.)
 * - `MY_PACKAGE_REPLACED` — an update can drop pending alarms.
 * - `TIME_SET` — the user (or the network) moved the clock.
 * - `TIMEZONE_CHANGED` — a DST/zone change shifts the wall-time mapping that
 *   recurring tasks are anchored to.
 *
 * All it does is hand off to [AlarmScheduler.rescheduleAll], which reads the
 * open tasks from Room and re-arms each future alarm (recurring tasks roll
 * forward from their unchanged anchor). The receiver does no other work.
 */
class AlarmBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        Log.i(TAG, "Received $action; rescheduling task alarms")
        AlarmScheduler.rescheduleAll(context.applicationContext)
    }

    companion object {
        const val TAG = "AlarmBoot"
    }
}
