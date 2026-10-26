package com.studyplanner.app.crypto

import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Turns a secret (password or recovery code) plus a salt into a 32-byte
 * key-encryption key (KEK) via PBKDF2-HMAC-SHA256.
 *
 * Passwords are additionally run through the hardware binding key so an
 * off-device copy of the slots can't be attacked. Recovery codes are not bound
 * to hardware — they must work from the laptop after a reinstall — but they are
 * high-entropy enough that offline guessing is hopeless regardless.
 */
object Kdf {

    private const val ITERATIONS = 210_000
    private const val KEY_BITS = 256

    fun deriveFromPassword(password: CharArray, salt: ByteArray): ByteArray {
        val stretched = pbkdf2(password, salt)
        val bound = HardwareKey.bind(stretched)
        stretched.fill(0)
        // Fold the hardware output back to 32 bytes (HMAC-SHA256 already is).
        return bound.copyOf(32)
    }

    fun deriveFromRecoveryCode(code: CharArray, salt: ByteArray): ByteArray =
        pbkdf2(code, salt)

    private fun pbkdf2(secret: CharArray, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(secret, salt, ITERATIONS, KEY_BITS)
        return try {
            SecretKeyFactory.getInstance("PBKDF2withHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
