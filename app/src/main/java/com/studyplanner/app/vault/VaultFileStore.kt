package com.studyplanner.app.vault

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.studyplanner.app.crypto.FileCrypto
import com.studyplanner.app.crypto.Vault
import com.studyplanner.app.data.AppDatabase
import com.studyplanner.app.data.Profile
import com.studyplanner.app.data.VaultItem
import java.io.File

/**
 * Stores files in the vault encrypted with the master public key (so importing
 * needs no unlock, same as recordings) and exports/views them with the private
 * key (needs unlock). Files are only ever stored and exported — never modified
 * in place.
 */
object VaultFileStore {

    private fun dir(context: Context) = File(context.filesDir, "vault_files").apply { mkdirs() }

    /** Imports [uri] into the vault. Returns the new item's row id, or -1 on failure. */
    suspend fun import(context: Context, uri: Uri): Long {
        val resolver = context.contentResolver
        val (name, size) = queryNameSize(context, uri)
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        val isImage = mime.startsWith("image/")

        // Copy the picked file to a temp plaintext, encrypt it, then delete the temp.
        val temp = File.createTempFile("imp_", ".tmp", context.cacheDir)
        val encFile = File(dir(context), "v_${System.currentTimeMillis()}_${name.hashCode()}.enc")
        return try {
            resolver.openInputStream(uri)?.use { input -> temp.outputStream().use { input.copyTo(it) } }
                ?: return -1
            FileCrypto.encrypt(temp, encFile, Vault.encryptor())
            AppDatabase.get(context, Profile.REAL).vaultDao().insert(
                VaultItem(
                    name = name,
                    mimeType = mime,
                    isImage = isImage,
                    encPath = encFile.absolutePath,
                    sizeBytes = if (size > 0) size else encFile.length(),
                    addedAt = System.currentTimeMillis(),
                ),
            )
        } catch (e: Exception) {
            encFile.delete()
            -1
        } finally {
            temp.delete()
        }
    }

    /** Decrypts a vault item to a temp cache file for viewing; caller deletes it. */
    fun decryptToCache(context: Context, item: VaultItem): File? {
        val decryptor = Vault.decryptor() ?: return null
        val out = File.createTempFile("view_", ".tmp", context.cacheDir)
        return try {
            FileCrypto.decrypt(File(item.encPath), out, decryptor)
            out
        } catch (e: Exception) {
            out.delete()
            null
        }
    }

    /** Decrypts a vault item straight into a user-chosen destination [dest]. */
    fun exportTo(context: Context, item: VaultItem, dest: Uri): Boolean {
        val decryptor = Vault.decryptor() ?: return false
        val tmp = File.createTempFile("exp_", ".tmp", context.cacheDir)
        return try {
            FileCrypto.decrypt(File(item.encPath), tmp, decryptor)
            context.contentResolver.openOutputStream(dest)?.use { out -> tmp.inputStream().use { it.copyTo(out) } }
                ?: return false
            true
        } catch (e: Exception) {
            false
        } finally {
            tmp.delete()
        }
    }

    suspend fun delete(context: Context, item: VaultItem) {
        File(item.encPath).delete()
        AppDatabase.get(context, Profile.REAL).vaultDao().delete(item)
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
