package com.studyplanner.app.data

import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import com.studyplanner.app.focus.FocusEngine
import android.content.Intent
import androidx.work.WorkManager
import com.studyplanner.app.crypto.Vault
import com.studyplanner.app.recording.AlarmScheduler
import com.studyplanner.app.phone.ShakeService
import com.studyplanner.app.recording.TimetableService
import com.studyplanner.app.todo.TodoAlarms
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File

/** What the wipe took, for the animation. [cloudCopies] are recordings that were already backed up and are left alone. */
data class DestroyReport(
    val recordings: Int = 0,
    val vaultFiles: Int = 0,
    val classes: Int = 0,
    val tasks: Int = 0,
    val cloudCopies: Int = 0,
)

/**
 * The lockdown password's effect: irreversibly erase everything this app keeps on the phone. Nothing in the
 * cloud is touched.
 *
 * The keys go first ([Vault.destroyKeys], already done by the time this runs), so the data is unreadable
 * even if the app is killed mid-wipe. A marker file makes the next start finish the job if that happens.
 */
object SelfDestruct {

    private const val MARKER = "wipe.pending"

    private fun marker(context: Context) = File(context.noBackupFilesDir, MARKER)

    /** True if a wipe was started and never finished (the process died part-way). */
    fun isPending(context: Context): Boolean = marker(context).exists()

    suspend fun execute(context: Context): DestroyReport = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        marker(app).apply { parentFile?.mkdirs() }.writeText("1")
        Vault.destroyKeys()

        // Quiet everything that could write new files while they're being deleted.
        runCatching { app.stopService(Intent(app, TimetableService::class.java)) }
        runCatching { app.stopService(Intent(app, ShakeService::class.java)) }
        runCatching { WorkManager.getInstance(app).cancelAllWork() }
        runCatching { AlarmScheduler.cancel(app) }
        runCatching { TodoAlarms.cancel(app) }
        runCatching { (app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancelAll() }

        val report = count(app)
        delay(400) // let a clip that was being cut off finish failing before its files are removed
        // If anything here fails the marker stays, so the next start finishes the job; the caller still gets
        // its report, so the screen carries on and closes the app either way.
        val completed = runCatching { wipeFiles(app) }.isSuccess
        if (completed) marker(app).delete()
        runCatching { Vault.init(app) } // back to "needs setup" in this process
        report
    }

    /** Ends the process and has Android clear whatever is left (preferences, work queue, stray files). */
    fun closeApp(context: Context) {
        // Android won't clear a device owner's data, so with the focus lock on, the app just ends. The wipe has already
        // deleted everything that matters; the focus lock and its rules stay on purpose, so a wipe is no way out of it.
        if (FocusEngine.isSetUp(context)) {
            android.os.Process.killProcess(android.os.Process.myPid())
            return
        }
        runCatching { (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).clearApplicationUserData() }
    }

    private suspend fun count(app: Context): DestroyReport = runCatching {
        val db = AppDatabase.get(app)
        val recordings = db.recordingDao().observeAll().first()
        DestroyReport(
            recordings = recordings.size,
            vaultFiles = db.vaultDao().observeAll().first().size,
            classes = db.scheduleDao().slotCount(),
            tasks = db.todoDao().observeAll().first().size,
            cloudCopies = recordings.count { it.uploaded },
        )
    }.getOrDefault(DestroyReport())

    private fun wipeFiles(app: Context) {
        app.filesDir.listFiles()?.forEach { it.deleteRecursively() }
        app.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
        // A video being recorded on Android 10 (other phones record into memory only).
        File(app.noBackupFilesDir, "vault_spill").deleteRecursively()
        // Room databases. WorkManager's own queue holds no user data and is in use, so it's left for [closeApp].
        app.databaseList().filterNot { it.startsWith("androidx.work") }.forEach { app.deleteDatabase(it) }
        File(app.applicationInfo.dataDir, "shared_prefs").listFiles()?.forEach { it.delete() }
        (app.getExternalFilesDirs(null) + app.externalCacheDirs).filterNotNull().forEach { dir ->
            dir.listFiles()?.forEach { it.deleteRecursively() }
        }
    }
}
