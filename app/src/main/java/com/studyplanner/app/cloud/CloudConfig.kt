package com.studyplanner.app.cloud

import android.content.Context
import com.studyplanner.app.crypto.AppSecretCipher
import org.json.JSONObject
import java.io.File

/** Which cloud backend to sync encrypted recordings to. */
enum class CloudType { NONE, WEBDAV }

/**
 * Cloud sync settings. For WebDAV (Nextcloud, a NAS, or your own server),
 * [baseUrl] is the folder to store files in, with [username]/[password] for
 * basic auth. Stored encrypted at rest via [AppSecretCipher].
 */
data class CloudConfig(
    val type: CloudType = CloudType.NONE,
    val baseUrl: String = "",
    val username: String = "",
    val password: String = "",
    val allowMobileData: Boolean = true,
) {
    fun toJson(): String = JSONObject().apply {
        put("type", type.name)
        put("baseUrl", baseUrl)
        put("username", username)
        put("password", password)
        put("allowMobileData", allowMobileData)
    }.toString()

    companion object {
        fun fromJson(s: String): CloudConfig {
            val o = JSONObject(s)
            return CloudConfig(
                type = runCatching { CloudType.valueOf(o.optString("type", "NONE")) }.getOrDefault(CloudType.NONE),
                baseUrl = o.optString("baseUrl"),
                username = o.optString("username"),
                password = o.optString("password"),
                allowMobileData = o.optBoolean("allowMobileData", true),
            )
        }
    }
}

/** Persists [CloudConfig] encrypted in a file the app can read even while locked. */
object CloudConfigStore {

    private fun file(context: Context) = File(context.filesDir, "cloud.cfg")

    fun load(context: Context): CloudConfig {
        val f = file(context)
        if (!f.exists()) return CloudConfig()
        return try {
            CloudConfig.fromJson(String(AppSecretCipher.decrypt(f.readBytes())))
        } catch (e: Exception) {
            CloudConfig()
        }
    }

    fun save(context: Context, config: CloudConfig) {
        file(context).writeBytes(AppSecretCipher.encrypt(config.toJson().toByteArray()))
    }
}
