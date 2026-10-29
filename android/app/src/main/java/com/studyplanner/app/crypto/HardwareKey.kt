package com.studyplanner.app.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

/**
 * A non-exportable HMAC key kept in the Android Keystore (StrongBox when the
 * device has it). We mix password-derived material through this key so that a
 * copy of the app's files, lifted off the phone, can't be brute-forced: without
 * this key — which never leaves the secure hardware — guesses can't be tested.
 */
object HardwareKey {

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val ALIAS = "sp_hmac_binding_v1"

    /** Creates the binding key if it doesn't already exist. */
    fun ensure() {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (ks.containsAlias(ALIAS)) return

        fun generate(strongBox: Boolean) {
            val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, ANDROID_KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                .setKeySize(256)
                .apply { if (strongBox) setIsStrongBoxBacked(true) }
                .build()
            gen.init(spec)
            gen.generateKey()
        }

        try {
            generate(strongBox = true)
        } catch (e: Exception) {
            // Most phones without a dedicated secure element reject StrongBox.
            Log.i(TAG, "StrongBox unavailable, using TEE-backed key", e)
            generate(strongBox = false)
        }
    }

    /** HMAC-SHA256 of [input] under the hardware key. */
    fun bind(input: ByteArray): ByteArray {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val key = ks.getKey(ALIAS, null) as SecretKey
        return Mac.getInstance("HmacSHA256").run {
            init(key)
            doFinal(input)
        }
    }

    /** Destroys the binding key, making every hardware-bound slot permanently undecryptable. */
    fun destroy() {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (ks.containsAlias(ALIAS)) ks.deleteEntry(ALIAS)
    }

    private const val TAG = "HardwareKey"
}
