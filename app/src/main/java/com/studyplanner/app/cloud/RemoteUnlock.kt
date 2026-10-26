package com.studyplanner.app.cloud

import android.content.Context
import android.util.Base64
import android.util.Log
import com.studyplanner.app.crypto.AppSecretCipher
import com.studyplanner.app.crypto.Kdf
import com.studyplanner.app.crypto.Vault
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Clears a lockdown from your laptop via the cloud folder.
 *
 * At setup we derive an HMAC key from the recovery code (its own salt) and keep
 * it Keystore-wrapped on the phone. On lockdown the phone drops a request file
 * (`planner_sync.json`) carrying a random id and the salt. The laptop script
 * `tools/unlock.py` re-derives the key from the recovery code, HMACs the id, and
 * writes `planner_ack.json`. The phone verifies that HMAC and lifts the lockdown.
 *
 * A roommate who can see the cloud can't forge the ack: the key comes from the
 * recovery code they don't have, and the phone's copy is in hardware-protected,
 * app-private storage they can't reach.
 */
object RemoteUnlock {

    private const val REQUEST_NAME = "planner_sync.json"
    private const val ACK_NAME = "planner_ack.json"
    private val rng = SecureRandom()

    private fun keyFile(context: Context) = File(context.filesDir, "vault/unlock.key")
    private fun markerFile(context: Context) = File(context.filesDir, "vault/unlock.marker")

    /** Called once at setup with the freshly generated recovery code. */
    fun provision(context: Context, recoveryCode: String) {
        val salt = ByteArray(16).also { rng.nextBytes(it) }
        val chars = recoveryCode.uppercase().filter { it != '-' && it != ' ' }.toCharArray()
        val key = try {
            Kdf.deriveFromRecoveryCode(chars, salt)
        } finally {
            chars.fill('\u0000')
        }
        val json = JSONObject().apply {
            put("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            put("key", Base64.encodeToString(key, Base64.NO_WRAP))
        }
        keyFile(context).writeBytes(AppSecretCipher.encrypt(json.toString().toByteArray()))
    }

    /** Posts the lockdown request to the cloud, once per lockdown. Safe to call often. */
    fun ensureRequestPosted(context: Context) {
        if (!Vault.isLockedDown) return
        if (markerFile(context).exists()) return
        val keyData = loadKeyData(context) ?: return
        val backend = CloudBackend.from(CloudConfigStore.load(context)) ?: return

        val id = randomHex(16)
        val request = JSONObject().apply {
            put("v", 1)
            put("id", id)
            put("salt", keyData.saltB64)
        }
        val tmp = File(context.cacheDir, REQUEST_NAME)
        tmp.writeText(request.toString())
        try {
            backend.upload(REQUEST_NAME, tmp)
            markerFile(context).writeText(id)
        } catch (e: Exception) {
            Log.e(TAG, "Could not post lockdown request", e)
        } finally {
            tmp.delete()
        }
    }

    /** Checks the cloud for a valid unlock ack; lifts lockdown if found. */
    fun poll(context: Context): Boolean {
        if (!Vault.isLockedDown) return false
        val id = markerFile(context).takeIf { it.exists() }?.readText()?.trim() ?: return false
        val keyData = loadKeyData(context) ?: return false
        val backend = CloudBackend.from(CloudConfigStore.load(context)) ?: return false

        val ackFile = File(context.cacheDir, ACK_NAME)
        return try {
            backend.download(ACK_NAME, ackFile)
            val ack = JSONObject(ackFile.readText())
            val ackId = ack.optString("id")
            val mac = ack.optString("mac")
            if (ackId == id && mac.isNotEmpty() && mac == hmacHex(keyData.key, id)) {
                Vault.clearLockdown()
                runCatching { backend.delete(ACK_NAME) }
                runCatching { backend.delete(REQUEST_NAME) }
                markerFile(context).delete()
                true
            } else {
                false
            }
        } catch (e: Exception) {
            false // ack not there yet, or network issue
        } finally {
            ackFile.delete()
        }
    }

    private class KeyData(val key: ByteArray, val saltB64: String)

    private fun loadKeyData(context: Context): KeyData? {
        val f = keyFile(context)
        if (!f.exists()) return null
        return try {
            val o = JSONObject(String(AppSecretCipher.decrypt(f.readBytes())))
            KeyData(Base64.decode(o.getString("key"), Base64.NO_WRAP), o.getString("salt"))
        } catch (e: Exception) {
            null
        }
    }

    private fun hmacHex(key: ByteArray, message: String): String {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }
        return mac.doFinal(message.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private fun randomHex(bytes: Int): String {
        val b = ByteArray(bytes).also { rng.nextBytes(it) }
        return b.joinToString("") { "%02x".format(it) }
    }

    private const val TAG = "RemoteUnlock"
}
