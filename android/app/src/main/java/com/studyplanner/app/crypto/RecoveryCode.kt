package com.studyplanner.app.crypto

import java.security.SecureRandom

/**
 * A high-entropy recovery code shown once at setup. The user writes it down and
 * keeps it off the phone; it unlocks the recovery slot and (later) the cloud
 * backup from the laptop. Format: 6 groups of 5 Crockford-base32 chars, e.g.
 * `K7QF2-9MZ4T-...` — about 150 bits, so it can't be guessed offline.
 */
object RecoveryCode {

    // Crockford base32: no I, L, O, U to avoid ambiguity when writing by hand.
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    private const val GROUPS = 6
    private const val GROUP_LEN = 5
    private val rng = SecureRandom()

    fun generate(): String {
        val sb = StringBuilder()
        repeat(GROUPS) { g ->
            if (g > 0) sb.append('-')
            repeat(GROUP_LEN) { sb.append(ALPHABET[rng.nextInt(ALPHABET.length)]) }
        }
        return sb.toString()
    }

    /** Normalises user input (strips spaces/dashes, upper-cases) for matching. */
    fun normalize(input: String): CharArray =
        input.trim().uppercase().filter { it != '-' && it != ' ' }.toCharArray()
}
