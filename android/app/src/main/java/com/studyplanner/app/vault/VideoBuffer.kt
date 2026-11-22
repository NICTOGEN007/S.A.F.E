package com.studyplanner.app.vault

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.io.Closeable
import java.io.File
import java.io.FileDescriptor
import java.io.InputStream

/**
 * Where the vault camera records a video before it is encrypted into the vault.
 *
 * A video file can't be encrypted as it is recorded: the phone's MP4 writer goes back and fills in the file's index at
 * the end. So the recording goes into a memfd, an anonymous file that lives only in memory: it has no name and no
 * place on disk, nothing else can open it, and it disappears when closed or if the app is killed. When recording
 * stops, it is encrypted into the vault and closed.
 *
 * Android 10 has no memfd. There the recording goes to a file in the app's private storage, which is encrypted and
 * deleted the moment recording stops; a file left by a crash is encrypted into the vault on the next start
 * ([recoverLeftovers]).
 */
class VideoBuffer private constructor(private val pfd: ParcelFileDescriptor, private val spill: File?) : Closeable {

    /** For the recorder to write to. */
    val descriptor: ParcelFileDescriptor get() = pfd

    val fileDescriptor: FileDescriptor get() = pfd.fileDescriptor

    /** True when the recording stays in memory only (every phone but Android 10). */
    val inMemory: Boolean get() = spill == null

    fun size(): Long = runCatching { Os.fstat(pfd.fileDescriptor).st_size }.getOrDefault(0L)

    /** Reads the recording from the start. The stream has its own descriptor; closing it leaves the buffer open. */
    fun openForReading(): InputStream {
        val copy = pfd.dup()
        Os.lseek(copy.fileDescriptor, 0, OsConstants.SEEK_SET)
        return ParcelFileDescriptor.AutoCloseInputStream(copy)
    }

    override fun close() {
        runCatching { pfd.close() }
        spill?.delete()
    }

    companion object {
        private const val MIN_LIMIT = 64L * 1024 * 1024
        private const val MAX_LIMIT = 1024L * 1024 * 1024

        private fun spillDir(context: Context) = File(context.noBackupFilesDir, "vault_spill")

        fun create(context: Context): VideoBuffer {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching {
                    val fd = Os.memfd_create("vault-video", 0)
                    try {
                        return VideoBuffer(ParcelFileDescriptor.dup(fd), null)
                    } finally {
                        Os.close(fd)
                    }
                }
            }
            val dir = spillDir(context).apply { mkdirs() }
            val file = File(dir, "rec_${System.currentTimeMillis()}.mp4")
            val mode = ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE
            return VideoBuffer(ParcelFileDescriptor.open(file, mode), file)
        }

        /**
         * How big a recording may grow: a third of the memory the phone has free right now, between 64 MB and 1 GB.
         * At full HD that is a few minutes to about ten.
         */
        fun sizeLimit(context: Context): Long {
            val info = ActivityManager.MemoryInfo()
            context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
            return limitFor(info.availMem)
        }

        internal fun limitFor(availableBytes: Long): Long = (availableBytes / 3).coerceIn(MIN_LIMIT, MAX_LIMIT)

        /** Android 10 only: encrypts any recording a crash left in private storage into the vault, then deletes it. */
        suspend fun recoverLeftovers(context: Context) {
            val files = spillDir(context).listFiles() ?: return
            for (file in files) {
                if (file.length() == 0L) {
                    file.delete()
                    continue
                }
                val pfd = runCatching { ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) }.getOrNull() ?: continue
                val id = VideoBuffer(pfd, null).use { VaultFileStore.addVideo(context, it, file.lastModified()) }
                // Only once it's safely in the vault: if encrypting failed (e.g. storage full), try again next start.
                if (id > 0) file.delete()
            }
        }
    }
}
