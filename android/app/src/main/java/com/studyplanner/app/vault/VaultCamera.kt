package com.studyplanner.app.vault

import android.content.Context
import com.studyplanner.app.StudyPlannerApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Saves what the vault camera takes. Encrypting needs only the public key, so this works whether the app is unlocked
 * (the camera inside the vault) or locked (the camera opened by the twist gesture over the lock screen). It runs in the
 * app's scope, so a photo or video still being encrypted when the camera closes is saved all the same.
 */
object VaultCamera {

    /** Encrypts [jpeg] into the vault; [onDone] gets, on the main thread, whether it was saved. */
    fun savePhoto(context: Context, jpeg: ByteArray, onDone: (Boolean) -> Unit) {
        val app = context.applicationContext
        StudyPlannerApp.appScope.launch {
            val ok = VaultFileStore.addPhoto(app, jpeg) > 0
            withContext(Dispatchers.Main) { onDone(ok) }
        }
    }

    /** Encrypts a finished recording into the vault, then closes [buffer], which frees its memory. */
    fun saveVideo(context: Context, buffer: VideoBuffer, takenAt: Long, onDone: (Boolean) -> Unit) {
        val app = context.applicationContext
        StudyPlannerApp.appScope.launch {
            val ok = try {
                VaultFileStore.addVideo(app, buffer, takenAt) > 0
            } finally {
                buffer.close()
            }
            withContext(Dispatchers.Main) { onDone(ok) }
        }
    }
}
