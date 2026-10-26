package com.studyplanner.app.ai

/** Where the sound sits inside a WAV file the server sent. */
class WavInfo(val sampleRate: Int, val channels: Int, val dataOffset: Int, val dataLength: Int)

object Wav {
    /**
     * Reads the header of a 16-bit PCM WAV, which is what the server's voice produces. Returns null for
     * anything else, so a surprise from the server becomes silence rather than a crash or noise.
     */
    fun parse(b: ByteArray): WavInfo? {
        if (b.size < 12 || tag(b, 0) != "RIFF" || tag(b, 8) != "WAVE") return null
        var pos = 12
        var rate = 0
        var channels = 0
        var bits = 0
        var pcm = false
        while (pos + 8 <= b.size) {
            val id = tag(b, pos)
            val size = le32(b, pos + 4)
            val body = pos + 8
            if (id == "fmt " && size >= 16 && body + 16 <= b.size) {
                pcm = le16(b, body) == 1
                channels = le16(b, body + 2)
                rate = le32(b, body + 4)
                bits = le16(b, body + 14)
            } else if (id == "data") {
                if (!pcm || bits != 16 || channels !in 1..2 || rate !in 8000..48000) return null
                // A streamed WAV can claim a size larger than what arrived; trust the bytes we have.
                val available = b.size - body
                val length = if (size < 0 || size > available) available else size
                val aligned = length - length % (2 * channels)
                return if (aligned > 0) WavInfo(rate, channels, body, aligned) else null
            }
            if (size < 0) return null
            pos = body + size + (size and 1) // chunks are padded to an even length
        }
        return null
    }

    private fun tag(b: ByteArray, at: Int) = String(b, at, 4, Charsets.ISO_8859_1)
    private fun le16(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
    private fun le32(b: ByteArray, at: Int) = le16(b, at) or (le16(b, at + 2) shl 16)
}
