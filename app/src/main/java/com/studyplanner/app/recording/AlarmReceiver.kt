package com.studyplanner.app.recording

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Fires at a slot's start and end. It only sends a command to the already-running
 * [TimetableService] (which holds the microphone grant) and then reschedules the
 * next occurrence — it never tries to start a microphone service itself.
 */
class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val label = intent.getStringExtra(EXTRA_LABEL)
        val command = when (intent.action) {
            ACTION_SLOT_START -> TimetableService.ACTION_START_RECORDING
            ACTION_SLOT_END -> TimetableService.ACTION_STOP_RECORDING
            else -> return
        }

        val serviceIntent = TimetableService.intent(context, command)
            .putExtra(TimetableService.EXTRA_LABEL, label)
        try {
            context.startService(serviceIntent)
        } catch (e: Exception) {
            // Service not running (e.g. killed by the OEM). The persistent
            // foreground service should normally keep it alive.
            Log.e(TAG, "Could not deliver command to service", e)
        }

        // Reschedule the following week's occurrence.
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                AlarmScheduler.rescheduleAll(context.applicationContext)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val TAG = "AlarmReceiver"
        const val ACTION_SLOT_START = "com.studyplanner.app.SLOT_START"
        const val ACTION_SLOT_END = "com.studyplanner.app.SLOT_END"
        const val EXTRA_SLOT_ID = "slot_id"
        const val EXTRA_LABEL = "label"
    }
}
