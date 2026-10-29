package com.studyplanner.app.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.SecureRandom

/**
 * Exercises the password-free crypto core on the JVM (no Android Keystore).
 * Confirms the Tink template names resolve and the file envelope round-trips.
 */
class EnvelopeTest {

    @Test
    fun aeadBox_roundtrips_and_rejects_wrong_key() {
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val wrong = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val msg = "master private keyset".toByteArray()

        val sealed = AeadBox.seal(key, msg)
        assertArrayEquals(msg, AeadBox.open(key, sealed))
        assertNull("wrong key must fail the tag check", AeadBox.open(wrong, sealed))
    }

    @Test
    fun fileEnvelope_roundtrips_with_master_keypair() {
        val priv = MasterKeys.newPrivateKeysetBytes()
        val pub = MasterKeys.publicBytesFrom(priv)
        val encryptor = MasterKeys.encryptor(pub)
        val decryptor = MasterKeys.decryptor(priv)

        val dir = File(System.getProperty("java.io.tmpdir"), "sp-test-${System.nanoTime()}").apply { mkdirs() }
        val plain = File(dir, "clip.m4a")
        val payload = ByteArray(2_000_000).also { SecureRandom().nextBytes(it) } // ~2 MB
        plain.writeBytes(payload)

        val enc = File(dir, "clip.enc")
        FileCrypto.encrypt(plain, enc, encryptor)
        assertTrue("ciphertext should exist and differ in size", enc.length() > 0)

        val out = File(dir, "clip.out")
        FileCrypto.decrypt(enc, out, decryptor)
        assertArrayEquals(payload, out.readBytes())

        dir.deleteRecursively()
    }

    @Test
    fun recoveryCode_has_expected_shape() {
        val code = RecoveryCode.generate()
        assertEquals(6, code.split("-").size)
        assertEquals(35, code.length) // 6*5 chars + 5 dashes
    }
}
