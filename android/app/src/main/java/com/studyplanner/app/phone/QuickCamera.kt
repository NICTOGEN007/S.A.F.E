package com.studyplanner.app.phone

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.net.toUri
import com.studyplanner.app.QuickCameraActivity
import com.studyplanner.app.R

/**
 * Opens the vault camera for the twist gesture.
 *
 * Android doesn't let a background service open a screen by itself. While S.A.F.E is on screen the camera opens
 * straight away. Otherwise a "full-screen" notification is posted: with the phone locked or its screen off, Android
 * opens the camera from it at once (over the lock screen, like the built-in camera gesture). While the phone is in use
 * in another app, Android shows it as a banner instead, and a tap opens the camera.
 */
object QuickCamera {
    const val NOTIFICATION_ID = 1006
    private const val CHANNEL_ID = "quick_camera"

    /** Set while S.A.F.E itself (the app or this camera) is on screen. */
    @Volatile var appVisible = false
    @Volatile var visible = false

    fun open(context: Context) {
        if (visible) return
        val intent = Intent(context, QuickCameraActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (appVisible && runCatching { context.startActivity(intent) }.isSuccess) return
        ensureChannel(context)
        val tap = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_timetable)
            .setContentTitle("Vault camera")
            .setContentText("Tap to open. Photos go only to the encrypted vault.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setContentIntent(tap)
            .setFullScreenIntent(tap, true)
            .setAutoCancel(true)
            .setSilent(true)
            .setTimeoutAfter(TIMEOUT_MS)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification) }
    }

    /** Android 14+ can withdraw the right to open a screen from a notification. */
    fun canOpenOverLockScreen(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
            context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()

    /** The system page where that right is given back. */
    fun fullScreenSettings(context: Context): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, "package:${context.packageName}".toUri())
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
        }

    private fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Vault camera gesture", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Opens the vault camera when you twist the phone twice."
                setSound(null, null)
                enableVibration(false) // the gesture buzzes by itself
                setShowBadge(false)
            },
        )
    }

    private const val TIMEOUT_MS = 15_000L
}
