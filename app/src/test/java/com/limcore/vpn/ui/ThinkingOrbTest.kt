package com.limcore.vpn.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

class ThinkingOrbTest {
    private val base = OrbMath.sphere(144)

    @Test
    fun `dots stay on the sphere and are drawn far to near`() {
        for (phase in listOf(0f, 0.22f, 0.5f, 0.78f)) {
            val dots = OrbMath.frame(base, phase)
            assertEquals(144, dots.size)
            dots.forEach { assertEquals(1f, sqrt(it.x * it.x + it.y * it.y + it.depth * it.depth), 1e-4f) }
            assertTrue(dots.zipWithNext().all { (a, b) -> a.depth <= b.depth })
        }
    }

    @Test
    fun `sphere, then one ring on the equator, then back`() {
        assertEquals(0f, OrbMath.squeeze(0f), 0f)
        assertEquals(1f, OrbMath.squeeze(0.44f), 1e-6f)
        assertEquals(1f, OrbMath.squeeze(0.5f), 0f)
        assertEquals(OrbMath.squeeze(0.2f), OrbMath.squeeze(0.8f), 1e-6f)
        // In the ring every dot is on the tilted equator: a flat ellipse, 24° seen from below.
        val ring = OrbMath.frame(base, 0.5f)
        assertTrue(ring.all { abs(hypot(it.x, it.depth / kotlin.math.cos(Math.toRadians(24.0)).toFloat()) - 1f) < 0.02f })
        val heights = ring.map { it.y }
        assertTrue(heights.max() - heights.min() < 0.85f) // sin(24°)·2 ≈ 0.81
    }

    @Test
    fun `spread evenly over the sphere at rest`() {
        val dots = OrbMath.frame(base, 0f)
        val up = dots.count { it.y > 0 }
        assertEquals(72f, up.toFloat(), 10f)
    }

    @Test
    fun `every dot gets a point on the icon's strokes`() {
        val arc = com.limcore.vpn.ui.morph.Stroke(
            List(48) { k -> com.limcore.vpn.ui.morph.P(4f + 16f * k / 47, 12f) },
            closed = false,
        )
        val targets = OrbMath.iconTargets(listOf(arc), OrbMath.sphere(60))
        assertEquals(60, targets.size)
        assertTrue(targets.all { it.y == 12f && it.x in 4f..20f })
        // Spread along the whole stroke, not bunched at one end.
        assertTrue(targets.minOf { it.x } < 5f && targets.maxOf { it.x } > 19f)
    }
}
