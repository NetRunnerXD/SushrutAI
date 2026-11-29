package ai.sushrut.designsystem

import androidx.compose.animation.core.SnapSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionTest {
    @Test fun `reduced motion turns every animation spec into a snap`() {
        val m = Motion(reduced = true)
        assertTrue(m.tween<Float>(MotionTokens.SCREEN) is SnapSpec)
        assertTrue(m.gentleSpring<Float>() is SnapSpec)
        assertTrue(m.pressSpring<Float>() is SnapSpec)
        assertTrue(Motion(reduced = false).tween<Float>(MotionTokens.CARD) !is SnapSpec)
    }

    @Test fun `reduced motion keeps the orb still across the whole animation loop`() {
        OrbState.entries.forEach { s ->
            val frames = (0..10).map { i -> OrbMath.frame(s, level = 0.5f, breath = i / 10f, phase = i / 10f, kick = 0f, reduced = true) }
            assertEquals("$s moved with reduced motion", 1, frames.distinct().size)
            assertNull(frames.first().ripple); assertNull(frames.first().arcStart)
        }
    }

    @Test fun `listening follows the real level and ripples only while the voice is loud`() {
        val quiet = OrbMath.frame(OrbState.LISTENING, 0.05f, 0f, 0.5f, 0f, false)
        val loud = OrbMath.frame(OrbState.LISTENING, 0.8f, 0f, 0.5f, 0f, false)
        assertTrue(loud.core > quiet.core)
        assertNull("no fake listening ripple in silence", quiet.ripple)
        assertTrue(loud.ripple != null)
    }

    @Test fun `thinking sweeps an arc, interruption shrinks then settles`() {
        assertEquals(180f, OrbMath.frame(OrbState.THINKING, 0f, 0f, 0.5f, 0f, false).arcStart!!, 0.01f)
        val hit = OrbMath.frame(OrbState.INTERRUPTED, 0f, 0f, 0f, kick = 1f, reduced = false)
        val settled = OrbMath.frame(OrbState.INTERRUPTED, 0f, 0f, 0f, kick = 0f, reduced = false)
        assertTrue(hit.core < settled.core)
    }

    @Test fun `the orb never draws outside its box`() {
        OrbState.entries.forEach { s -> listOf(0f, 1f).forEach { lv ->
            val f = OrbMath.frame(s, lv, 1f, 1f, 1f, false)
            assertTrue("$s core", f.core <= 1f); assertTrue("$s inner", f.innerGlow <= 1f)
        } }
    }
}
