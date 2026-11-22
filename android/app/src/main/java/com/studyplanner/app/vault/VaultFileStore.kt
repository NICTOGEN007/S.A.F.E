package com.studyplanner.app.vault

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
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
 * Nothing here writes a vault file to disk in the clear: imports and camera photos are encrypted as they stream in,
 * and images are decrypted into memory to be shown. Only an export, to a place the person picks, writes plaintext.
 */
object VaultFileStore {

    private fun dir(context: Context) = File(context.filesDir, "vault_files").apply { mkdirs() }

    /** Imports [uri] into the vault. Returns the new item's row id, or -1 on failure. */
    suspend fun import(context: Context, uri: Uri): Long {
        val resolver = context.contentResolver
        val (name, size) = queryNameSize(context, uri)
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        return store(context, name, mime, size) { out ->
            val input = resolver.openInputStream(uri) ?: return@store false
            input.use { FileCrypto.encrypt(it, out, Vault.encryptor()) }
            true
        }
    }

    /**
     * Adds a photo from the in-app camera. [jpeg] only ever lives in memory; it is encrypted straight into the vault.
     * Returns the new item's row id, or -1 on failure.
     */
    suspend fun addPhoto(context: Context, jpeg: ByteArray, takenAt: Long = System.currentTimeMillis()): Long =
        store(context, photoName(takenAt), "image/jpeg", jpeg.size.toLong()) { out ->
            ByteArrayInputStream(jpeg).use { FileCrypto.encrypt(it, out, Vault.encryptor()) }
            true
        }

    private suspend fun store(context: Context, name: String, mime: String, size: Long, encrypt: (File) -> Boolean): Long {
        val encFile = File(dir(context), "v_${System.currentTimeMillis()}_${name.hashCode()}.enc")
        return try {
            if (!encrypt(encFile)) {
                encFile.delete()
                return -1
            }
            AppDatabase.get(context, Profile.REAL).vaultDao().insert(
                VaultItem(
                    name = name,
                    mimeType = mime,
                    isImage = mime.startsWith("image/"),
                    encPath = encFile.absolutePath,
                    sizeBytes = if (size > 0) size else encFile.length(),
                    addedAt = System.currentTimeMillis(),
                ),
            )
        } catch (e: Exception) {
            encFile.delete()
            -1
        }
    }

    /**
     * Decrypts an image item into memory and decodes it, scaled down so its longer side is at most [maxDim].
     * Returns null when locked, or if the item isn't a readable image.
     */
    fun decodeImage(item: VaultItem, maxDim: Int): Bitmap? {
        val decryptor = Vault.decryptor() ?: return null
        return try {
            val bytes = FileCrypto.openDecrypting(File(item.encPath), decryptor).use { it.readAtMost(MAX_IMAGE_BYTES) }
                ?: return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            BitmapFactory.decodeByteArray(
                bytes, 0, bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, maxDim) },
            )
        } catch (e: Exception) {
            null
        }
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

    suspend fun delete(context: Context, item: VaultItem) {
        File(item.encPath).delete()
        AppDatabase.get(context, Profile.REAL).vaultDao().delete(item)
    }

    /** "Photo 2026-11-22 14.03.12.jpg", in the phone's time zone. */
    internal fun photoName(takenAt: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        "Photo " + PHOTO_TIME.format(Instant.ofEpochMilli(takenAt).atZone(zone)) + ".jpg"

    /** The power-of-two shrink that brings the longer side of a [width] x [height] image down to at most [maxDim]. */
    internal fun sampleSize(width: Int, height: Int, maxDim: Int): Int {
        var sample = 1
        val largest = maxOf(width, height)
        while (largest / sample > maxDim) sample *= 2
        return sample
    }

    private val PHOTO_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm.ss")

    // A camera photo is a few MB; refuse to pull anything absurd into memory to show it.
    private const val MAX_IMAGE_BYTES = 64 * 1024 * 1024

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
