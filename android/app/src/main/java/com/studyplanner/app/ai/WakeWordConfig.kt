package com.studyplanner.app.ai

import android.content.Context
import android.net.Uri
import com.studyplanner.app.crypto.AppSecretCipher
import org.json.JSONObject
import java.io.File

/**
 * The hands-free wake word: whether it's on, the Picovoice AccessKey it needs, and which word to wait for.
 * Kept encrypted at rest with [AppSecretCipher] under filesDir, so a lockdown wipe removes it with everything else.
 */
data class WakeWordConfig(
    val enabled: Boolean = false,
    val accessKey: String = "",
    /** A [BUILT_IN] word's name (Porcupine's own list), used when [customWord] is false. */
    val keyword: String = DEFAULT_KEYWORD,
    /** Use the imported .ppn file instead of a built-in word. */
    val customWord: Boolean = false,
    val sensitivity: Float = DEFAULT_SENSITIVITY,
    /** Let spoken commands (open an app, call, text, timers...) act on the phone instead of the assistant answering. */
    val commands: Boolean = false,
) {
    val hasKey: Boolean get() = accessKey.isNotBlank()

    /** What to call the word on screen. */
    val label: String get() = if (customWord) "your custom word" else keyword.lowercase().replace('_', ' ')

    fun toJson(): String = JSONObject()
        .put("enabled", enabled).put("accessKey", accessKey).put("keyword", keyword)
        .put("customWord", customWord).put("sensitivity", sensitivity.toDouble()).put("commands", commands).toString()

    companion object {
        const val DEFAULT_KEYWORD = "JARVIS"
        const val DEFAULT_SENSITIVITY = 0.6f

        /** Porcupine's ready-made words, as the names of its `BuiltInKeyword` values. */
        val BUILT_IN = listOf(
            "JARVIS", "COMPUTER", "ALEXA", "BUMBLEBEE", "PORCUPINE", "PICOVOICE", "TERMINATOR",
            "HEY_GOOGLE", "OK_GOOGLE", "HEY_SIRI", "AMERICANO", "BLUEBERRY", "GRAPEFRUIT", "GRASSHOPPER",
        )

        fun fromJson(s: String): WakeWordConfig {
            val o = JSONObject(s)
            return WakeWordConfig(
                enabled = o.optBoolean("enabled", false),
                accessKey = o.optString("accessKey"),
                keyword = o.optString("keyword", DEFAULT_KEYWORD).takeIf { it in BUILT_IN } ?: DEFAULT_KEYWORD,
                customWord = o.optBoolean("customWord", false),
                sensitivity = o.optDouble("sensitivity", DEFAULT_SENSITIVITY.toDouble()).toFloat().coerceIn(0f, 1f),
                commands = o.optBoolean("commands", false),
            )
        }
    }
}

object WakeWordConfigStore {
    private fun file(context: Context) = File(context.filesDir, "wake.cfg")

    /** The imported custom wake word (.ppn), a Picovoice model tied to the AccessKey that made it. */
    fun customFile(context: Context) = File(context.filesDir, "wake.ppn")

    fun load(context: Context): WakeWordConfig {
        val f = file(context)
        if (!f.exists()) return WakeWordConfig()
        return try {
            WakeWordConfig.fromJson(String(AppSecretCipher.decrypt(f.readBytes())))
        } catch (e: Exception) {
            WakeWordConfig()
        }
    }

    fun save(context: Context, config: WakeWordConfig) {
        file(context).writeBytes(AppSecretCipher.encrypt(config.toJson().toByteArray()))
    }

    /** Copies a .ppn the person picked into private storage. Returns false if it couldn't be read. */
    fun importCustom(context: Context, uri: Uri): Boolean = try {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes(MAX_PPN_BYTES) }
        if (bytes == null || bytes.isEmpty()) false else { customFile(context).writeBytes(bytes); true }
    } catch (e: Exception) {
        false
    }

    fun clear(context: Context) {
        file(context).delete()
        customFile(context).delete()
    }

    // A real .ppn is a few KB; refuse to slurp anything absurd.
    private const val MAX_PPN_BYTES = 1_000_000

    private fun java.io.InputStream.readBytes(limit: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > limit) return null
        }
        return out.toByteArray()
    }
}
