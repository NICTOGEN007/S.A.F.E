package com.studyplanner.app.focus

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.studyplanner.app.MainActivity
import com.studyplanner.app.R
import com.studyplanner.app.StudyPlannerApp
import kotlinx.coroutines.launch

/**
 * Bans a newly installed game or Instagram within a moment of it being installed.
 *
 * Android only tells a running app about new installs, so this keeps S.A.F.E running, but it does nothing else: no
 * sensors, no timers, no wake locks. It sleeps until Android reports an install and then runs [FocusEngine.apply]
 * once, so it costs practically no battery. Android requires a notification for it; it's silent and minimized.
 */
class FocusWatchService : Service() {

    private val installs = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val app = context.applicationContext
            StudyPlannerApp.appScope.launch { FocusEngine.apply(app) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (!startInForeground()) {
            stopSelf()
            return
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, installs, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        isRunning = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!FocusEngine.isSetUp(this)) stopSelf()
        return START_STICKY
    }

    override fun onDestroy() {
        if (isRunning) runCatching { unregisterReceiver(installs) }
        isRunning = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startInForeground(): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification())
        }
        true
    } catch (e: Exception) {
        Log.w(TAG, "Could not start the install watcher", e)
        false
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, StudyPlannerApp.CHANNEL_ID)
            .setContentTitle("Focus lock on")
            .setContentText("Instagram and games stay blocked, including new installs.")
            .setSmallIcon(R.drawable.ic_stat_timetable)
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    companion object {
        private const val TAG = "FocusWatch"
        // Ids are listed in ShakeService: 1007 is this one.
        private const val NOTIFICATION_ID = 1007

        @Volatile var isRunning = false
            private set

        /** Starts the watcher if the lock is set up and it isn't running. A device owner may start it from anywhere. */
        fun ensureRunning(context: Context) {
            if (isRunning || !FocusEngine.isSetUp(context)) return
            runCatching { context.startForegroundService(Intent(context, FocusWatchService::class.java)) }
                .onFailure { Log.w(TAG, "Could not start the install watcher", it) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FocusWatchService::class.java))
        }
    }
}
