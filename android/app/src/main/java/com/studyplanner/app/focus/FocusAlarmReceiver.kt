package com.studyplanner.app.focus

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Wakes at the focus lock's next change (a study window starting or ending, midnight, the limit) to re-apply it. */
class FocusAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                FocusEngine.apply(context.applicationContext)
            } finally {
                pending.finish()
            }
        }
    }
}
