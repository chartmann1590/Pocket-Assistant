package com.charles.pocketassistant.alarm

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.charles.pocketassistant.R
import com.charles.pocketassistant.data.db.PocketAssistantDatabase
import com.charles.pocketassistant.di.AppModule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Round-14 Route B: WindowManager overlay for the alarm when notifications are
 * denied but the user has granted "display over other apps"
 * (SYSTEM_ALERT_WINDOW).
 *
 * The overlay shows the task title, optional due text, and Snooze/Dismiss
 * buttons that send the same broadcast intent as [AlarmActivity] — so the
 * semantics are identical (snooze reschedules, dismiss silences without
 * completing the task).
 *
 * This overlay is not subject to the Android 17 background-activity-launch
 * blocks that killed the other notification-denied paths, because it does not
 * launch an activity — it adds a window directly.
 *
 * Lifecycle:
 * - [show] is called by [AlarmRingService.onStartCommand] when the presentation
 *   plan is [AlarmPresentation.Plan.OVERLAY].
 * - [hide] is called by [AlarmRingService.stopRinging] when the alarm stops
 *   (auto-stop, dismiss, or snooze).
 *
 * The controller is a simple object with static state (one overlay at a time).
 */
object AlarmOverlayController {
    private const val TAG = "AlarmOverlay"

    private var overlayView: View? = null
    private var windowManager: WindowManager? = null
    private var currentTaskId: String = ""

    /**
     * Show the alarm overlay for the given task.
     *
     * @param context the service context (must be a foreground service context
     *   to have the overlay permission).
     * @param taskId the task id.
     * @param title the task title (already localized by the caller).
     */
    fun show(context: Context, taskId: String, title: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            Log.w(TAG, "Overlay not supported below API 23; ignoring")
            return
        }
        if (!android.provider.Settings.canDrawOverlays(context)) {
            Log.w(TAG, "Overlay permission not granted; ignoring")
            return
        }

        // If an overlay is already showing, hide it first.
        hide(context)

        currentTaskId = taskId
        windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

        try {
            // Build the overlay view programmatically (no XML layout needed).
            val container = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(48, 48, 48, 48)
                setBackgroundColor(0xCC000000.toInt()) // Semi-transparent black
            }

            val titleView = TextView(context).apply {
                text = title
                textSize = 24f
                setTextColor(0xFFFFFFFF.toInt())
                gravity = Gravity.CENTER
            }
            container.addView(
                titleView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )

            val dueTextView = TextView(context).apply {
                textSize = 16f
                setTextColor(0xFFCCCCCC.toInt())
                gravity = Gravity.CENTER
                visibility = View.GONE
            }
            container.addView(
                dueTextView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )

            val buttonRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(0, 32, 0, 0)
            }

            val snoozeButton = Button(context).apply {
                text = context.getString(R.string.alarm_action_snooze)
                setOnClickListener { act(context, taskId, snooze = true) }
            }
            buttonRow.addView(
                snoozeButton,
                LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
            )

            val dismissButton = Button(context).apply {
                text = context.getString(R.string.alarm_action_dismiss)
                setOnClickListener { act(context, taskId, snooze = false) }
            }
            buttonRow.addView(
                dismissButton,
                LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
            )

            container.addView(
                buttonRow,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )

            val hintView = TextView(context).apply {
                text = context.getString(R.string.alarm_screen_hint)
                textSize = 12f
                setTextColor(0xFFAAAAAA.toInt())
                gravity = Gravity.CENTER
                setPadding(0, 16, 0, 0)
            }
            container.addView(
                hintView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )

            val params = WindowManager.LayoutParams().apply {
                type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else {
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.TYPE_PHONE
                }
                flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                format = PixelFormat.TRANSLUCENT
                gravity = Gravity.CENTER
                width = WindowManager.LayoutParams.MATCH_PARENT
                height = WindowManager.LayoutParams.MATCH_PARENT
            }

            windowManager?.addView(container, params)
            overlayView = container
            Log.i(TAG, "Overlay shown for task $taskId")

            // Load due text asynchronously.
            loadDueText(context, taskId, dueTextView)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to show overlay for task $taskId", e)
        }
    }

    /**
     * Hide the overlay if it is currently showing.
     *
     * @param context the service context.
     */
    fun hide(context: Context) {
        if (overlayView != null && windowManager != null) {
            try {
                windowManager?.removeView(overlayView)
                Log.i(TAG, "Overlay hidden")
            } catch (e: Exception) {
                Log.w(TAG, "Failed to remove overlay view", e)
            }
            overlayView = null
            windowManager = null
        }
        currentTaskId = ""
    }

    /**
     * Send the Snooze or Dismiss broadcast intent.
     */
    private fun act(context: Context, taskId: String, snooze: Boolean) {
        Log.i(TAG, "Overlay action: ${if (snooze) "Snooze" else "Dismiss"} for task $taskId")
        val action = AlarmActionReceiver.actionIntent(context, taskId, snooze)
        context.sendBroadcast(action)
        // The ring service will stop and hide the overlay via stopRinging().
    }

    /**
     * Load the due text for the task and update the overlay TextView.
     */
    private fun loadDueText(context: Context, taskId: String, dueTextView: TextView) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        scope.launch {
            try {
                val dueText = withContext(Dispatchers.IO) { dueTextFor(context, taskId) }
                if (dueText.isNotBlank() && overlayView != null && currentTaskId == taskId) {
                    dueTextView.text = context.getString(R.string.alarm_due_prefix, dueText)
                    dueTextView.visibility = View.VISIBLE
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not load due text for task $taskId", e)
            }
        }
    }

    /**
     * Load the due text for a task from the database.
     */
    private suspend fun dueTextFor(context: Context, taskId: String): String {
        return try {
            val db: PocketAssistantDatabase = AppModule.instance(context.applicationContext)
            val task = db.taskDao().getById(taskId)
            task?.let {
                val due = it.dueAt
                if (due != null && due > 0) {
                    // Format in the task's own time zone.
                    com.charles.pocketassistant.data.recurrence.RecurrenceEngine
                        .millisToLocalString(due, it.timeZone)
                } else ""
            } ?: ""
        } catch (e: Exception) {
            Log.w(TAG, "Database error loading due text for task $taskId", e)
            ""
        }
    }
}
