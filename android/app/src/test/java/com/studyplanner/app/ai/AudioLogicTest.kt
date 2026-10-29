package com.studyplanner.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class AudioLogicTest {

    /** A WAV as Python's wave module writes it (and Piper produces). */
    private fun wav(samples: Int, rate: Int = 22050, channels: Int = 1, bits: Int = 16, claimedSize: Int? = null): ByteArray {
        val data = ByteArray(samples * channels * bits / 8) { 1 }
        val out = ByteArrayOutputStream()
        fun le32(v: Int) = out.write(byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte()))
        fun le16(v: Int) = out.write(byteArrayOf(v.toByte(), (v shr 8).toByte()))
        out.write("RIFF".toByteArray()); le32(36 + data.size); out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); le32(16); le16(1); le16(channels); le32(rate)
        le32(rate * channels * bits / 8); le16(channels * bits / 8); le16(bits)
        out.write("data".toByteArray()); le32(claimedSize ?: data.size); out.write(data)
        return out.toByteArray()
    }

    @Test fun `reads a normal voice file`() {
        val info = Wav.parse(wav(1000))!!
        assertEquals(22050, info.sampleRate)
        assertEquals(1, info.channels)
        assertEquals(44, info.dataOffset)
        assertEquals(2000, info.dataLength)
    }

    @Test fun `trusts the bytes that arrived over an oversized length`() {
        assertEquals(2000, Wav.parse(wav(1000, claimedSize = -1))!!.dataLength)
        assertEquals(2000, Wav.parse(wav(1000, claimedSize = 999_999))!!.dataLength)
    }

    @Test fun `refuses what it cannot play`() {
        assertNull(Wav.parse(ByteArray(0)))
        assertNull(Wav.parse("RIFFxxxxWAVE".toByteArray()))
        assertNull(Wav.parse(wav(100, bits = 8)))
        assertNull(Wav.parse(wav(100, channels = 6)))
        assertNull(Wav.parse(wav(0)))
        assertNotNull(Wav.parse(wav(100, channels = 2)))
    }

    private fun run(e: Endpointer, levels: List<Int>): Endpointer.Verdict {
        var last = Endpointer.Verdict.Listening
        for (l in levels) {
            last = e.feed(l)
            if (last != Endpointer.Verdict.Listening) break
        }
        return last
    }

    private fun quiet(ms: Int) = List(ms / 50) { 80 }
    private fun loud(ms: Int) = List(ms / 50) { 3000 }

    @Test fun `finishes after a pause that follows speech`() {
        val e = Endpointer(50)
        assertEquals(Endpointer.Verdict.Finished, run(e, quiet(400) + loud(1500) + quiet(2000)))
        assertTrue(e.heardSpeech)
    }

    @Test fun `keeps listening through a short breath between words`() {
        val e = Endpointer(50)
        assertEquals(Endpointer.Verdict.Listening, run(e, quiet(400) + loud(600) + quiet(700) + loud(600)))
    }

    @Test fun `gives up when nobody speaks`() {
        val e = Endpointer(50)
        assertEquals(Endpointer.Verdict.NothingSaid, run(e, quiet(9000)))
        assertFalse(e.heardSpeech)
    }

    @Test fun `a single click is not speech`() {
        val e = Endpointer(50)
        assertEquals(Endpointer.Verdict.NothingSaid, run(e, quiet(400) + listOf(5000) + quiet(8000)))
    }

    @Test fun `a noisy room raises the bar`() {
        val e = Endpointer(50)
        // Steady background at 600: a level that would be speech in a quiet room is not here.
        val verdict = run(e, List(200) { 700 })
        assertEquals(Endpointer.Verdict.NothingSaid, verdict)
    }

    @Test fun `loudness follows the sound slice by slice`() {
        // 100 frames of silence then 100 of a loud constant tone.
        val quiet = ByteArray(200)
        val loud = ByteArray(200) { if (it % 2 == 0) 0x00 else 0x20 } // 0x2000 = 8192
        val file = wav(0).copyOfRange(0, 44) + quiet + loud
        val info = WavInfo(22050, 1, 44, 400)
        val env = Wav.envelope(file, info, 100)
        assertEquals(2, env.size)
        assertEquals(0f, env[0], 0.001f)
        assertEquals(0.875f, env[1], 0.01f) // 8192/32768 = 0.25, times the speech gain of 3.5
    }

    @Test fun `loudness handles negative samples and a short last slice`() {
        val data = ByteArray(6) { if (it % 2 == 0) 0x00 else 0xE0.toByte() } // 0xE000 = -8192
        val info = WavInfo(22050, 1, 0, 6)
        val env = Wav.envelope(data, info, 2)
        assertEquals(2, env.size)
        assertEquals(0.875f, env[0], 0.01f)
        assertEquals(0.875f, env[1], 0.01f)
    }
}
