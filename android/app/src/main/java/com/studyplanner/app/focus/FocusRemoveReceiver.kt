package com.studyplanner.app.focus

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * The only way to remove the focus lock, **for the testing period only**: there's deliberately no button in the app.
 * It answers a command sent over USB from a computer:
 *
 *     adb shell am broadcast -a com.studyplanner.app.REMOVE_FOCUS_LOCK -n com.studyplanner.app/.focus.FocusRemoveReceiver
 *
 * The manifest guards it with the DUMP permission, which only the USB shell (and Android itself) holds: no app on the
 * phone can send it. The final version deletes this receiver, and from then on the lock is permanent.
 */
class FocusRemoveReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val ok = FocusEngine.remove(context.applicationContext)
                // Checked over USB with `adb shell dpm list-owners`: empty once it's gone.
                Log.i("FocusRemove", if (ok) "Focus lock removed" else "Focus lock could not be removed")
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION = "com.studyplanner.app.REMOVE_FOCUS_LOCK"
    }
}
