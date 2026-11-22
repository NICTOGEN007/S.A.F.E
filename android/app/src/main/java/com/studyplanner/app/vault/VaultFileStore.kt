package com.studyplanner.app.vault

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import com.studyplanner.app.crypto.FileCrypto
import com.studyplanner.app.crypto.Vault
import com.studyplanner.app.data.AppDatabase
import com.studyplanner.app.data.Profile
import com.studyplanner.app.data.VaultItem
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Stores files in the vault encrypted with the master public key (so adding needs no unlock, same as recordings) and
 * exports/views them with the private key (needs unlock). Files are only ever stored and exported, never modified in
 * place.
 *
 * Nothing here writes a vault file to disk in the clear: imports, camera photos and notes are encrypted as they stream
 * in, videos are recorded into memory first (see [VideoBuffer]), and images and notes are decrypted into memory to be
 * shown. Only an export, to a place the person picks, writes plaintext.
 *
 * Each image and video also gets a small thumbnail for the vault's grid, encrypted the same way, next to it as
 * `<file>.thumb`. It is made when the item is added, or for images the first time it's shown, for images added before
 * thumbnails existed.
 *
 * Notes are the one thing changed after they're added: saving an edited note writes a new encrypted file and drops the
 * old one.
 */
object VaultFileStore {

    /** The longer side of a grid thumbnail, in pixels. */
    const val THUMB_PX = 320

    private fun dir(context: Context) = File(context.filesDir, "vault_files").apply { mkdirs() }

    private fun thumbFile(encPath: String) = File("$encPath.thumb")

    /** Imports [uri] into the vault. Returns the new item's row id, or -1 on failure. */
    suspend fun import(context: Context, uri: Uri): Long {
        val resolver = context.contentResolver
        val (name, size) = queryNameSize(context, uri)
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        val thumb: (() -> Bitmap?)? = if (VaultKinds.kindOf(mime, name) == VaultKind.Image) {
            // A second read of the picked file, straight into memory, just to draw the thumbnail.
            { resolver.openInputStream(uri)?.use { it.readAtMost(MAX_IMAGE_BYTES) }?.let { thumbnailOf(it) } }
        } else {
            null
        }
        return store(context, name, mime, size, thumb) { out ->
            val input = resolver.openInputStream(uri) ?: return@store false
            input.use { FileCrypto.encrypt(it, out, Vault.encryptor()) }
            true
        }
    }

    /**
     * Adds a photo from the in-app camera. [jpeg] only ever lives in memory; it is encrypted straight into the vault.
     * Returns the new item's row id, or -1 on failure.
     */
    suspend fun addPhoto(
        context: Context,
        jpeg: ByteArray,
        takenAt: Long = System.currentTimeMillis(),
        name: String = photoName(takenAt),
    ): Long =
        store(context, name, "image/jpeg", jpeg.size.toLong(), { thumbnailOf(jpeg) }) { out ->
            ByteArrayInputStream(jpeg).use { FileCrypto.encrypt(it, out, Vault.encryptor()) }
            true
        }

    /**
     * Adds a video the vault camera recorded into [buffer] (in memory; see [VideoBuffer]). The caller closes the buffer
     * afterwards, which frees the memory. Returns the new item's row id, or -1 on failure.
     */
    suspend fun addVideo(context: Context, buffer: VideoBuffer, takenAt: Long): Long {
        val size = buffer.size()
        if (size <= 0) return -1
        return store(context, videoName(takenAt), "video/mp4", size, { videoThumbnail(buffer) }) { out ->
            buffer.openForReading().use { FileCrypto.encrypt(it, out, Vault.encryptor()) }
            true
        }
    }

    // --- notes ---

    /** Adds a note written in the vault. Returns the new item's row id, or -1 on failure. */
    suspend fun addNote(context: Context, text: String, writtenAt: Long = System.currentTimeMillis()): Long {
        val bytes = text.toByteArray(Charsets.UTF_8)
        return store(context, noteName(writtenAt), VaultKinds.NOTE_MIME, bytes.size.toLong(), null) { out ->
            ByteArrayInputStream(bytes).use { FileCrypto.encrypt(it, out, Vault.encryptor()) }
            true
        }
    }

    /** A note's text, decrypted into memory. Null when locked or unreadable. */
    fun readNote(item: VaultItem): String? {
        val decryptor = Vault.decryptor() ?: return null
        return runCatching {
            FileCrypto.openDecrypting(File(item.encPath), decryptor).use { it.readAtMost(MAX_NOTE_BYTES) }
                ?.toString(Charsets.UTF_8)
        }.getOrNull()
    }

    /**
     * Saves [text] over a note: a fresh encrypted file replaces the old one, and the row points at it. Returns the
     * updated item, or null if it couldn't be saved (the old note is then left as it was).
     */
    suspend fun updateNote(context: Context, item: VaultItem, text: String): VaultItem? {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val encFile = newEncFile(context, item.name)
        return try {
            ByteArrayInputStream(bytes).use { FileCrypto.encrypt(it, encFile, Vault.encryptor()) }
            val updated = item.copy(encPath = encFile.absolutePath, sizeBytes = bytes.size.toLong())
            AppDatabase.get(context, Profile.REAL).vaultDao().update(updated)
            File(item.encPath).delete()
            updated
        } catch (e: Exception) {
            encFile.delete()
            null
        }
    }

    private suspend fun store(
        context: Context,
        name: String,
        mime: String,
        size: Long,
        thumb: (() -> Bitmap?)?,
        encrypt: (File) -> Boolean,
    ): Long {
        val encFile = newEncFile(context, name)
        return try {
            if (!encrypt(encFile)) {
                encFile.delete()
                return -1
            }
            // A missing thumbnail is made later, when the grid first shows the image; it must never stop the add.
            runCatching { thumb?.invoke()?.let { saveThumb(encFile.absolutePath, it) } }
            AppDatabase.get(context, Profile.REAL).vaultDao().insert(
                VaultItem(
                    name = name,
                    mimeType = mime,
                    isImage = VaultKinds.kindOf(mime, name) == VaultKind.Image,
                    encPath = encFile.absolutePath,
                    sizeBytes = if (size > 0) size else encFile.length(),
                    addedAt = System.currentTimeMillis(),
                ),
            )
        } catch (e: Exception) {
            encFile.delete()
            thumbFile(encFile.absolutePath).delete()
            -1
        }
    }

    // Unique even for two files added in the same millisecond under the same name.
    private fun newEncFile(context: Context, name: String): File {
        val dir = dir(context)
        var n = 0
        while (true) {
            val f = File(dir, "v_${System.currentTimeMillis()}_${name.hashCode()}${if (n == 0) "" else "_$n"}.enc")
            if (!f.exists()) return f
            n++
        }
    }

    /**
     * Decrypts an image item into memory and decodes it, upright, scaled down so its longer side is at most about
     * [maxDim]. Returns null when locked, or if the item isn't a readable image.
     */
    fun decodeImage(item: VaultItem, maxDim: Int): Bitmap? {
        val decryptor = Vault.decryptor() ?: return null
        return try {
            val bytes = FileCrypto.openDecrypting(File(item.encPath), decryptor).use { it.readAtMost(MAX_IMAGE_BYTES) }
                ?: return null
            decodeUpright(bytes, maxDim)
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }
    }

    /**
     * The grid thumbnail of an image item, decrypted into memory. Made (and saved, encrypted) on first use for images
     * added before thumbnails existed. Null when locked, or for anything that isn't a readable image.
     */
    fun loadThumb(item: VaultItem): Bitmap? {
        val decryptor = Vault.decryptor() ?: return null
        val saved = thumbFile(item.encPath)
        if (saved.exists()) {
            runCatching {
                val bytes = FileCrypto.openDecrypting(saved, decryptor).use { it.readBytes() }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }.getOrNull()?.let { return it }
        }
        if (VaultKinds.kindOf(item) != VaultKind.Image) return null
        val thumb = decodeImage(item, THUMB_PX)?.let { fitWithin(it, THUMB_PX) } ?: return null
        runCatching { saveThumb(item.encPath, thumb) }
        return thumb
    }

    /** Decrypts a vault item straight into a user-chosen destination [dest]. */
    fun exportTo(context: Context, item: VaultItem, dest: Uri): Boolean {
        val decryptor = Vault.decryptor() ?: return false
        return try {
            val out = context.contentResolver.openOutputStream(dest) ?: return false
            out.use { o -> FileCrypto.openDecrypting(File(item.encPath), decryptor).use { it.copyTo(o) } }
            true
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Exports several items into a folder the person picked ([tree], from the system's folder picker). Each gets its
     * vault name, made unique by the picker's provider if it's taken. Returns how many were exported.
     */
    fun exportToFolder(context: Context, items: List<VaultItem>, tree: Uri): Int {
        val resolver = context.contentResolver
        val folder = runCatching {
            DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        }.getOrNull() ?: return 0
        return items.count { item ->
            runCatching {
                val dest = DocumentsContract.createDocument(resolver, folder, exportMime(item), item.name) ?: return@runCatching false
                exportTo(context, item, dest).also { ok -> if (!ok) DocumentsContract.deleteDocument(resolver, dest) }
            }.getOrDefault(false)
        }
    }

    /** What an item is exported as: a note leaves as a plain text file. */
    private fun exportMime(item: VaultItem) =
        if (item.mimeType == VaultKinds.NOTE_MIME) "text/plain" else item.mimeType.ifBlank { "application/octet-stream" }

    suspend fun delete(context: Context, item: VaultItem) {
        File(item.encPath).delete()
        thumbFile(item.encPath).delete()
        AppDatabase.get(context, Profile.REAL).vaultDao().delete(item)
    }

    // --- images ---

    private fun thumbnailOf(bytes: ByteArray): Bitmap? = decodeUpright(bytes, THUMB_PX)?.let { fitWithin(it, THUMB_PX) }

    /** A frame from the start of a recorded video, for its grid tile. */
    private fun videoThumbnail(buffer: VideoBuffer): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(buffer.fileDescriptor)
            retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, THUMB_PX, THUMB_PX)
                ?.let { fitWithin(it, THUMB_PX) }
        } catch (e: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun saveThumb(encPath: String, thumb: Bitmap) {
        val jpeg = ByteArrayOutputStream().use { out ->
            thumb.compress(Bitmap.CompressFormat.JPEG, THUMB_QUALITY, out)
            out.toByteArray()
        }
        ByteArrayInputStream(jpeg).use { FileCrypto.encrypt(it, thumbFile(encPath), Vault.encryptor()) }
    }

    /** Decodes [bytes] shrunk to about [maxDim], turned the way the camera's EXIF tag says (BitmapFactory ignores it). */
    private fun decodeUpright(bytes: ByteArray, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val bitmap = BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, maxDim) },
        ) ?: return null
        val orientation = runCatching {
            ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val matrix = orientationMatrix(orientation) ?: return bitmap
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            .also { if (it !== bitmap) bitmap.recycle() }
    }

    /** The turn (and mirror) that puts an image with EXIF [orientation] the right way up; null when it already is. */
    private fun orientationMatrix(orientation: Int): Matrix? = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> Matrix().apply { setRotate(90f) }
        ExifInterface.ORIENTATION_ROTATE_180 -> Matrix().apply { setRotate(180f) }
        ExifInterface.ORIENTATION_ROTATE_270 -> Matrix().apply { setRotate(270f) }
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> Matrix().apply { setScale(-1f, 1f) }
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> Matrix().apply { setScale(1f, -1f) }
        ExifInterface.ORIENTATION_TRANSPOSE -> Matrix().apply { setRotate(90f); postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_TRANSVERSE -> Matrix().apply { setRotate(270f); postScale(-1f, 1f) }
        else -> null
    }

    /** Scales [bitmap] down (never up) so its longer side is at most [maxDim]. */
    private fun fitWithin(bitmap: Bitmap, maxDim: Int): Bitmap {
        val (w, h) = fitSize(bitmap.width, bitmap.height, maxDim)
        if (w == bitmap.width && h == bitmap.height) return bitmap
        return Bitmap.createScaledBitmap(bitmap, w, h, true).also { if (it !== bitmap) bitmap.recycle() }
    }

    /** The size a [width] x [height] image takes when shrunk (never grown) so its longer side is at most [maxDim]. */
    internal fun fitSize(width: Int, height: Int, maxDim: Int): Pair<Int, Int> {
        val largest = maxOf(width, height)
        if (largest <= maxDim) return width to height
        val scale = maxDim.toDouble() / largest
        return maxOf(1, (width * scale).toInt()) to maxOf(1, (height * scale).toInt())
    }

    /** "Photo 2026-11-22 14.03.12.jpg", in the phone's time zone. */
    internal fun photoName(takenAt: Long, zone: ZoneId = ZoneId.systemDefault()): String = timedName("Photo", takenAt, "jpg", zone)

    internal fun videoName(takenAt: Long, zone: ZoneId = ZoneId.systemDefault()): String = timedName("Video", takenAt, "mp4", zone)

    /** A note's name in the list of files is only its date: its title is inside it, encrypted. */
    internal fun noteName(writtenAt: Long, zone: ZoneId = ZoneId.systemDefault()): String = timedName("Note", writtenAt, "txt", zone)

    internal fun timedName(prefix: String, at: Long, ext: String, zone: ZoneId = ZoneId.systemDefault()): String =
        "$prefix " + PHOTO_TIME.format(Instant.ofEpochMilli(at).atZone(zone)) + ".$ext"

    /** The power-of-two shrink that brings the longer side of a [width] x [height] image down to at most [maxDim]. */
    internal fun sampleSize(width: Int, height: Int, maxDim: Int): Int {
        var sample = 1
        val largest = maxOf(width, height)
        while (largest / sample > maxDim) sample *= 2
        return sample
    }

    private val PHOTO_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm.ss")

    private const val THUMB_QUALITY = 80

    // A camera photo is a few MB; refuse to pull anything absurd into memory to show it.
    private const val MAX_IMAGE_BYTES = 64 * 1024 * 1024

    /** Far more than anyone types; it keeps a corrupt or huge "note" from filling memory. */
    const val MAX_NOTE_BYTES = 2 * 1024 * 1024

    private fun InputStream.readAtMost(limit: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > limit) return null
        }
        return out.toByteArray()
    }

    private fun queryNameSize(context: Context, uri: Uri): Pair<String, Long> {
        var name = "file"
        var size = -1L
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
            if (c.moveToFirst()) {
                if (nameIdx >= 0) c.getString(nameIdx)?.let { name = it }
                if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
            }
        }
        return name to size
    }
}
