package com.studyplanner.app.ai

import android.content.Context
import com.studyplanner.app.crypto.AppSecretCipher
import org.json.JSONObject
import java.io.File

/**
 * Where the assistant server is and the secret that lets this phone talk to it. Kept encrypted at rest with
 * [AppSecretCipher], in a file under filesDir, so a lockdown wipe removes it with everything else.
 */
data class AiConfig(
    val address: String = "",
    val token: String = "",
    /** Whether typed questions are answered aloud. Spoken questions always are. */
    val speakReplies: Boolean = false,
) {
    val isSet: Boolean get() = address.isNotBlank() && token.isNotBlank()

    fun toJson(): String = JSONObject()
        .put("address", address).put("token", token).put("speakReplies", speakReplies).toString()

    companion object {
        fun fromJson(s: String): AiConfig {
            val o = JSONObject(s)
            return AiConfig(o.optString("address"), o.optString("token"), o.optBoolean("speakReplies", false))
        }
    }
}

/** The outcome of tidying up what was typed into the server address box. */
sealed interface AddressCheck {
    data class Ok(val url: String) : AddressCheck
    data class Bad(val reason: String) : AddressCheck
}

object AiAddress {
    /**
     * Turns "name.duckdns.org", "https://name.duckdns.org" or a full "wss://name.duckdns.org/ws" into the
     * socket address. Traffic carries your voice and the token, so only encrypted wss:// is accepted;
     * [allowInsecure] (debug builds, for talking to a server on this computer) also permits ws://.
     */
    fun normalize(input: String, allowInsecure: Boolean = false): AddressCheck {
        var s = input.trim()
        if (s.isEmpty()) return AddressCheck.Bad("Enter the server address.")
        if (s.any { it.isWhitespace() }) return AddressCheck.Bad("The address can't contain spaces.")
        val scheme = s.substringBefore("://", missingDelimiterValue = "").lowercase()
        s = when (scheme) {
            "" -> "wss://$s"
            "wss" -> s
            "https" -> "wss://" + s.substringAfter("://")
            "ws", "http" ->
                if (allowInsecure) "ws://" + s.substringAfter("://")
                else return AddressCheck.Bad("Use an encrypted address (wss://). Plain ws:// would expose your voice and token.")
            else -> return AddressCheck.Bad("Unsupported address type \"$scheme://\". Use wss://.")
        }
        val rest = s.substringAfter("://")
        val host = rest.substringBefore('/').substringBefore('?')
        if (host.isEmpty() || host.startsWith(":")) return AddressCheck.Bad("The address has no host name.")
        val hostOnly = host.substringBefore(':').trimEnd('.')
        if (hostOnly.isEmpty() || !hostOnly.all { it.isLetterOrDigit() || it == '-' || it == '.' }) {
            return AddressCheck.Bad("That doesn't look like a host name.")
        }
        // The server's socket lives at /ws; a bare host name means that.
        val path = rest.removePrefix(host).substringBefore('?')
        if (path.isEmpty() || path == "/") s = s.trimEnd('/') + "/ws"
        return AddressCheck.Ok(s)
    }
}

object AiConfigStore {
    private fun file(context: Context) = File(context.filesDir, "ai.cfg")

    fun load(context: Context): AiConfig {
        val f = file(context)
        if (!f.exists()) return AiConfig()
        return try {
            AiConfig.fromJson(String(AppSecretCipher.decrypt(f.readBytes())))
        } catch (e: Exception) {
            AiConfig()
        }
    }

    fun save(context: Context, config: AiConfig) {
        file(context).writeBytes(AppSecretCipher.encrypt(config.toJson().toByteArray()))
    }

    fun clear(context: Context) {
        file(context).delete()
    }
}
