package com.studyplanner.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PairingLinkTest {

    private val token = "k".repeat(43)

    @Test fun `a link from the PC gives the socket address and the token`() {
        val pairing = PairingLink.parse("safe-pair://pair?address=pc.tail1.ts.net&token=$token")
        assertEquals(Pairing("wss://pc.tail1.ts.net/ws", token), pairing)
    }

    @Test fun `escaped characters are decoded`() {
        val pairing = PairingLink.parse("safe-pair://pair?address=wss%3A%2F%2Fpc.example.org%2Fws&token=$token")
        assertEquals("wss://pc.example.org/ws", pairing?.address)
    }

    @Test fun `other schemes are ignored`() {
        assertNull(PairingLink.parse("https://pc.example.org/?address=pc.example.org&token=$token"))
        assertNull(PairingLink.parse(null))
    }

    @Test fun `a short token is refused`() {
        assertNull(PairingLink.parse("safe-pair://pair?address=pc.example.org&token=short"))
    }

    @Test fun `a missing part is refused`() {
        assertNull(PairingLink.parse("safe-pair://pair?token=$token"))
        assertNull(PairingLink.parse("safe-pair://pair?address=pc.example.org"))
    }

    @Test fun `an unencrypted address is refused`() {
        assertNull(PairingLink.parse("safe-pair://pair?address=ws%3A%2F%2F192.168.1.4%3A8765&token=$token"))
    }

    @Test fun `a bad escape is refused instead of crashing`() {
        assertNull(PairingLink.parse("safe-pair://pair?address=pc.example.org&token=%zz$token"))
    }
}
