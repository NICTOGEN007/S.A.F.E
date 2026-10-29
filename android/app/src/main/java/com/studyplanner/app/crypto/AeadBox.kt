package com.studyplanner.app.crypto

import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AES-256-GCM for small blobs (the wrapped vault secret in each slot).
 * Output format is `nonce(12) || ciphertext+tag`. A wrong key fails the GCM
 * tag check, which is exactly how we tell "right password" from "wrong".
 */
object AeadBox {

    private const val NONCE_LEN = 12
    private const val TAG_BITS = 128
    private val rng = SecureRandom()

    fun seal(key: ByteArray, plaintext: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE_LEN).also { rng.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        }
        val ct = cipher.doFinal(plaintext)
        return nonce + ct
    }

    /** Returns the plaintext, or null if the key is wrong (tag mismatch). */
    fun open(key: ByteArray, blob: ByteArray): ByteArray? {
        if (blob.size <= NONCE_LEN) return null
        val nonce = blob.copyOfRange(0, NONCE_LEN)
        val ct = blob.copyOfRange(NONCE_LEN, blob.size)
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
                doFinal(ct)
            }
        } catch (e: AEADBadTagException) {
            null
        }
    }
}
