package com.studyplanner.app.ai

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiProtocolTest {

    private val wav = byteArrayOf(1, 2, 3)

    @Test fun `a spoken chunk is held until its sound arrives`() {
        val pairer = FramePairer()
        assertNull(pairer.onText("""{"type":"reply_chunk","text":"Hello there.","audio":true}"""))
        val message = pairer.onBinary(wav) as ServerMessage.ReplyChunk
        assertEquals("Hello there.", message.text)
        assertArrayEquals(wav, message.audio)
    }

    @Test fun `a chunk without sound comes out at once`() {
        val message = FramePairer().onText("""{"type":"reply_chunk","text":"Hi.","audio":false}""") as ServerMessage.ReplyChunk
        assertEquals("Hi.", message.text)
        assertNull(message.audio)
    }

    @Test fun `announcements and whole replies are paired the same way`() {
        val pairer = FramePairer()
        assertNull(pairer.onText("""{"type":"announcement","text":"Stand up.","audio":true}"""))
        assertTrue(pairer.onBinary(wav) is ServerMessage.Announcement)
        assertNull(pairer.onText("""{"type":"reply","text":"Limit reached.","audio":true}"""))
        assertTrue(pairer.onBinary(wav) is ServerMessage.Reply)
    }

    @Test fun `plain messages parse`() {
        val pairer = FramePairer()
        assertEquals(ServerMessage.Transcript("what time is it"), pairer.onText("""{"type":"transcript","text":"what time is it"}"""))
        assertEquals(ServerMessage.ReplyEnd("All of it."), pairer.onText("""{"type":"reply_end","text":"All of it."}"""))
        assertEquals(ServerMessage.Empty, pairer.onText("""{"type":"empty"}"""))
        assertEquals(ServerMessage.Cancelled, pairer.onText("""{"type":"cancelled"}"""))
        assertEquals(ServerMessage.Error("Speech-to-text failed."), pairer.onText("""{"type":"error","message":"Speech-to-text failed."}"""))
    }

    @Test fun `junk is ignored`() {
        val pairer = FramePairer()
        assertNull(pairer.onText("not json"))
        assertNull(pairer.onText("""{"type":"something_new"}"""))
        assertNull(pairer.onBinary(wav)) // sound with no header
    }

    @Test fun `a header whose sound never came is delivered without it`() {
        val pairer = FramePairer()
        assertNull(pairer.onText("""{"type":"reply_chunk","text":"Lost.","audio":true}"""))
        val lost = pairer.onText("""{"type":"reply_end","text":"Lost."}""") as ServerMessage.ReplyChunk
        assertEquals("Lost.", lost.text)
        assertNull(lost.audio)
    }

    @Test fun `requests are the documented JSON`() {
        // Key order in JSON means nothing, so compare the fields rather than the string.
        val text = JSONObject(AiRequests.text("hi", false))
        assertEquals("text", text.getString("type"))
        assertEquals("hi", text.getString("text"))
        assertEquals(false, text.getBoolean("speak"))
        val start = JSONObject(AiRequests.audioStart(16000))
        assertEquals("audio_start", start.getString("type"))
        assertEquals(16000, start.getInt("sample_rate"))
    }

    @Test fun `a bare host name becomes the secure socket address`() {
        assertEquals(AddressCheck.Ok("wss://me.duckdns.org/ws"), AiAddress.normalize("me.duckdns.org"))
        assertEquals(AddressCheck.Ok("wss://me.duckdns.org/ws"), AiAddress.normalize("  https://me.duckdns.org/ "))
        assertEquals(AddressCheck.Ok("wss://me.duckdns.org/ws"), AiAddress.normalize("wss://me.duckdns.org/ws"))
        assertEquals(AddressCheck.Ok("wss://me.duckdns.org:8443/ws"), AiAddress.normalize("me.duckdns.org:8443"))
    }

    @Test fun `unencrypted addresses are refused unless allowed`() {
        assertTrue(AiAddress.normalize("ws://192.168.1.5:8765/ws") is AddressCheck.Bad)
        assertTrue(AiAddress.normalize("http://me.duckdns.org") is AddressCheck.Bad)
        assertEquals(AddressCheck.Ok("ws://127.0.0.1:8765/ws"), AiAddress.normalize("ws://127.0.0.1:8765/ws", allowInsecure = true))
    }

    @Test fun `nonsense addresses are refused`() {
        listOf("", "   ", "ftp://x.org", "wss://", "my server.org", "wss://:8765/ws", "wss://bad_host!/ws").forEach {
            assertTrue("'$it' should be refused", AiAddress.normalize(it) is AddressCheck.Bad)
        }
    }
}
