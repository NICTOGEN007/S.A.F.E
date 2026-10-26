package com.studyplanner.app.crypto

import com.google.crypto.tink.HybridDecrypt
import com.google.crypto.tink.HybridEncrypt
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.hybrid.HybridConfig
import com.google.crypto.tink.streamingaead.StreamingAeadConfig

/**
 * The master ECIES key pair. The public half encrypts (available even when the
 * app is locked, so the recorder can protect new audio); the private half
 * decrypts (only after an unlock). Keysets are serialized to bytes here; the
 * private bytes are what each slot stores, wrapped under a KEK.
 */
object MasterKeys {

    private const val HYBRID_TEMPLATE = "ECIES_P256_HKDF_HMAC_SHA256_AES128_GCM"

    @Volatile private var initialized = false

    fun init() {
        if (initialized) return
        synchronized(this) {
            if (!initialized) {
                HybridConfig.register()
                StreamingAeadConfig.register()
                initialized = true
            }
        }
    }

    /** Generates a new private keyset and returns its serialized secret bytes. */
    fun newPrivateKeysetBytes(): ByteArray {
        init()
        val handle = KeysetHandle.generateNew(KeyTemplates.get(HYBRID_TEMPLATE))
        return TinkProtoKeysetFormat.serializeKeyset(handle, InsecureSecretKeyAccess.get())
    }

    /** Serialized public keyset derived from the given private keyset bytes. */
    fun publicBytesFrom(privateBytes: ByteArray): ByteArray {
        init()
        val priv = parsePrivate(privateBytes)
        return TinkProtoKeysetFormat.serializeKeysetWithoutSecret(priv.publicKeysetHandle)
    }

    fun encryptor(publicBytes: ByteArray): HybridEncrypt {
        init()
        val pub = TinkProtoKeysetFormat.parseKeysetWithoutSecret(publicBytes)
        return pub.getPrimitive(HybridEncrypt::class.java)
    }

    fun decryptor(privateBytes: ByteArray): HybridDecrypt {
        init()
        return parsePrivate(privateBytes).getPrimitive(HybridDecrypt::class.java)
    }

    private fun parsePrivate(bytes: ByteArray): KeysetHandle =
        TinkProtoKeysetFormat.parseKeyset(bytes, InsecureSecretKeyAccess.get())
}
