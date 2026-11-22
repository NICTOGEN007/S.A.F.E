package com.studyplanner.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.app.NotificationManagerCompat
import com.studyplanner.app.phone.QuickCamera
import com.studyplanner.app.ui.CameraScreen
import com.studyplanner.app.ui.GlassTheme

/**
 * The vault camera on its own, opened by the twist gesture. It shows over the lock screen and turns the screen on,
 * like the phone's own camera does. It holds no key and can't reach the vault or the rest of the app: it only adds
 * photos and videos, encrypted with the public key. It closes as soon as it leaves the screen, and never appears in
 * the recent apps.
 */
class QuickCameraActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        enableEdgeToEdge()
        NotificationManagerCompat.from(this).cancel(QuickCamera.NOTIFICATION_ID)
        setContent {
            GlassTheme { CameraScreen(onClose = ::finish, lockedNote = true) }
        }
    }

    override fun onStart() {
        super.onStart()
        QuickCamera.visible = true
    }

    override fun onStop() {
        QuickCamera.visible = false
        super.onStop()
        // Gone from the screen means gone: it must never wait in the background over the lock screen.
        if (!isChangingConfigurations) finish()
    }
}
