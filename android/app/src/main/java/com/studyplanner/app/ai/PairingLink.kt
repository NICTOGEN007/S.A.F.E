package com.studyplanner.app.ai

import java.net.URLDecoder

/** What a pairing QR code carries: where the server is and the token that lets this phone use it. */
data class Pairing(val address: String, val token: String)

/**
 * The link the PC's `python -m tools.pair --qr` draws as a QR code:
 * `safe-pair://pair?address=<host>&token=<token>`. Scanning it with the phone's camera opens the app, which
 * asks before saving anything. Anything that isn't a well-formed link for an encrypted address is ignored.
 */
object PairingLink {
    const val SCHEME = "safe-pair"
    private const val MIN_TOKEN = 32 // the server refuses to start with a shorter one

    fun parse(link: String?): Pairing? {
        if (link == null) return null
        val scheme = link.substringBefore("://", missingDelimiterValue = "")
        if (!scheme.equals(SCHEME, ignoreCase = true)) return null
        val query = link.substringAfter('?', missingDelimiterValue = "").substringBefore('#')
        val params = query.split('&').filter { it.isNotEmpty() }.associate {
            val key = it.substringBefore('=')
            val value = it.substringAfter('=', missingDelimiterValue = "")
            key to runCatching { URLDecoder.decode(value, "UTF-8") }.getOrElse { return null }
        }
        val token = params["token"]?.trim() ?: return null
        if (token.length < MIN_TOKEN || token.any { it.isWhitespace() }) return null
        val address = when (val checked = AiAddress.normalize(params["address"] ?: return null)) {
            is AddressCheck.Ok -> checked.url
            is AddressCheck.Bad -> return null
        }
        return Pairing(address, token)
    }
}
