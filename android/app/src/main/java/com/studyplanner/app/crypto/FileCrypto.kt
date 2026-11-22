package com.studyplanner.app.crypto

import com.google.crypto.tink.HybridDecrypt
import com.google.crypto.tink.HybridEncrypt
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.TinkProtoKeysetFormat
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream

/**
 * Encrypts a file with a fresh per-file data key (DEK), streamed so a long
 * lecture never has to fit in memory. The DEK is wrapped with the master public
 * key and written into the file header, so encryption needs only the public key
 * (works while locked); decryption needs the master private key (needs unlock).
 *
 * File layout: `MAGIC(4) | wrappedDekLen(int) | wrappedDek | streamingCiphertext`
 */
object FileCrypto {

    private const val STREAM_TEMPLATE = "AES256_GCM_HKDF_1MB"
    private val MAGIC = byteArrayOf('S'.code.toByte(), 'P'.code.toByte(), '1'.code.toByte(), 0)
    private val AAD = "studyplanner-file".toByteArray()

    fun encrypt(plain: File, out: File, encryptor: HybridEncrypt) {
        plain.inputStream().use { encrypt(it, out, encryptor) }
    }

    /**
     * Encrypts everything read from [plain] into [out]. Nothing is written in the clear, so a photo held in memory or a
     * picked file's stream goes straight to ciphertext. The caller closes [plain].
     */
    fun encrypt(plain: InputStream, out: File, encryptor: HybridEncrypt) {
        MasterKeys.init()
        val dekHandle = KeysetHandle.generateNew(KeyTemplates.get(STREAM_TEMPLATE))
        val dekBytes = TinkProtoKeysetFormat.serializeKeyset(dekHandle, InsecureSecretKeyAccess.get())
        val wrapped = encryptor.encrypt(dekBytes, AAD)
        val streaming = dekHandle.getPrimitive(StreamingAead::class.java)

        out.outputStream().use { fileOut ->
            DataOutputStream(fileOut).apply {
                write(MAGIC)
                writeInt(wrapped.size)
                write(wrapped)
                flush()
            }
            streaming.newEncryptingStream(fileOut, AAD).use { enc -> plain.copyTo(enc) }
        }
    }

    fun decrypt(enc: File, out: File, decryptor: HybridDecrypt) {
        openDecrypting(enc, decryptor).use { plainIn ->
            out.outputStream().use { plainIn.copyTo(it) }
        }
    }

    /** Opens a decrypting stream over [enc]; caller closes it. */
    fun openDecrypting(enc: File, decryptor: HybridDecrypt): InputStream {
        MasterKeys.init()
        val raw = enc.inputStream()
        val header = DataInputStream(raw)
        val magic = ByteArray(4).also { header.readFully(it) }
        require(magic.contentEquals(MAGIC)) { "Not a S.A.F.E encrypted file" }
        val wrappedLen = header.readInt()
        require(wrappedLen in 1..8192) { "Corrupt header" }
        val wrapped = ByteArray(wrappedLen).also { header.readFully(it) }
        val dekBytes = decryptor.decrypt(wrapped, AAD)
        val dekHandle = TinkProtoKeysetFormat.parseKeyset(dekBytes, InsecureSecretKeyAccess.get())
        val streaming = dekHandle.getPrimitive(StreamingAead::class.java)
        // `raw` is now positioned at the streaming ciphertext.
        return streaming.newDecryptingStream(raw, AAD)
    }
}
