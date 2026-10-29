package com.studyplanner.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OrbSimTest {

    private fun run(sim: OrbSim, seconds: Float, mode: OrbMode, level: Float) {
        repeat((seconds * 60).toInt()) { sim.step(1f / 60, mode, level) }
    }

    @Test fun `rises fast and falls slowly`() {
        val sim = OrbSim()
        run(sim, 0.15f, OrbMode.Listening, 1f)
        val up = sim.shown
        assertTrue("should have mostly risen in 150 ms, was $up", up > 0.8f)
        run(sim, 0.15f, OrbMode.Listening, 0f)
        assertTrue("should still be well above rest 150 ms after the voice stops", sim.shown > 0.3f)
        run(sim, 2f, OrbMode.Listening, 0f)
        assertEquals(0.05f, sim.shown, 0.02f)
    }

    @Test fun `idle ignores the voice level`() {
        val sim = OrbSim()
        run(sim, 1f, OrbMode.Idle, 1f)
        assertEquals(0f, sim.shown, 0.001f)
    }

    @Test fun `colours ease to the new mode`() {
        val sim = OrbSim()
        run(sim, 3f, OrbMode.Speaking, 0f)
        // Speaking core is #ffa03c.
        assertEquals(1f, sim.a[0], 0.02f)
        assertEquals(0x3c / 255f, sim.a[2], 0.02f)
    }

    @Test fun `thinking swirls and the others do not`() {
        val sim = OrbSim()
        run(sim, 3f, OrbMode.Thinking, 0f)
        assertTrue(sim.swirl > 0.95f)
        run(sim, 3f, OrbMode.Idle, 0f)
        assertTrue(sim.swirl < 0.05f)
    }

    @Test fun `speaking sends ripples outwards and listening draws them in`() {
        val speaking = OrbSim()
        run(speaking, 2f, OrbMode.Speaking, 1f)
        assertTrue(speaking.ringPower.any { it > 0f })
        assertTrue(speaking.ringPower.none { it < 0f })

        val listening = OrbSim()
        run(listening, 2f, OrbMode.Listening, 1f)
        assertTrue(listening.ringPower.any { it < 0f })
    }

    @Test fun `no ripples while idle or thinking`() {
        val sim = OrbSim()
        run(sim, 2f, OrbMode.Idle, 1f)
        run(sim, 2f, OrbMode.Thinking, 1f)
        assertTrue(sim.ringAge.all { it < 0f })
    }

    @Test fun `a ripple finishes and frees its slot`() {
        val sim = OrbSim()
        run(sim, 0.5f, OrbMode.Speaking, 1f)
        assertTrue(sim.ringAge.any { it >= 0f })
        run(sim, OrbSim.RING_LIFE + 0.2f, OrbMode.Idle, 0f)
        assertTrue(sim.ringAge.all { it < 0f })
    }
}
