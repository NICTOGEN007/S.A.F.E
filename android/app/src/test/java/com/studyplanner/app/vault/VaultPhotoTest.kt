package com.studyplanner.app.vault

import android.view.Surface
import com.studyplanner.app.crypto.FileCrypto
import com.studyplanner.app.crypto.MasterKeys
import com.studyplanner.app.ui.surfaceRotation
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.security.SecureRandom
import java.time.LocalDateTime
import java.time.ZoneId

class VaultPhotoTest {

    @Test fun photosAreNamedByWhenTheyWereTaken() {
        val utc = ZoneId.of("UTC")
        val at = LocalDateTime.of(2026, 11, 22, 14, 3, 12).atZone(utc).toInstant().toEpochMilli()
        assertEquals("Photo 2026-11-22 14.03.12.jpg", VaultFileStore.photoName(at, utc))
    }

    @Test fun imagesAreShrunkByPowersOfTwoUntilTheyFit() {
        assertEquals(1, VaultFileStore.sampleSize(2000, 1500, 2048))
        assertEquals(2, VaultFileStore.sampleSize(4032, 3024, 2048))
        assertEquals(4, VaultFileStore.sampleSize(3024, 8160, 2048)) // portrait 50 MP-ish
        assertEquals(16, VaultFileStore.sampleSize(4032, 3024, 256)) // camera thumbnail
    }

    @Test fun photoBytesAreEncryptedWithoutAPlaintextFileAndComeBackIntact() {
        val priv = MasterKeys.newPrivateKeysetBytes()
        val encryptor = MasterKeys.encryptor(MasterKeys.publicBytesFrom(priv))
        val dir = File(System.getProperty("java.io.tmpdir"), "vault-photo-${System.nanoTime()}").apply { mkdirs() }
        try {
            // A fake 3 MB "JPEG" that only ever exists in memory.
            val jpeg = ByteArray(3_000_000).also { SecureRandom().nextBytes(it) }
            jpeg[0] = 0xFF.toByte(); jpeg[1] = 0xD8.toByte()
            val enc = File(dir, "v.enc")
            ByteArrayInputStream(jpeg).use { FileCrypto.encrypt(it, enc, encryptor) }

            assertEquals(listOf("v.enc"), dir.list()!!.toList()) // nothing else was written
            val head = enc.readBytes().copyOf(4)
            assertFalse(head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte()) // not stored as a JPEG

            val back = FileCrypto.openDecrypting(enc, MasterKeys.decryptor(priv)).use { it.readBytes() }
            assertArrayEquals(jpeg, back)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun photosFollowHowThePhoneIsHeld() {
        assertEquals(Surface.ROTATION_0, surfaceRotation(0))
        assertEquals(Surface.ROTATION_0, surfaceRotation(350))
        assertEquals(Surface.ROTATION_270, surfaceRotation(90)) // turned to the left
        assertEquals(Surface.ROTATION_180, surfaceRotation(180))
        assertEquals(Surface.ROTATION_90, surfaceRotation(270))
    }
}
