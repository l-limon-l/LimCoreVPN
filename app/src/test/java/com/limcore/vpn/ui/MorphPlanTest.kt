package com.limcore.vpn.ui

import com.limcore.vpn.ui.morph.MorphPlan
import com.limcore.vpn.ui.morph.P
import com.limcore.vpn.ui.morph.Stroke
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs

class MorphPlanTest {
    /** A polyline resampled to MorphPlan.POINTS points (straight segments only). */
    private fun line(vararg xy: Float): Stroke {
        val pts = xy.toList().chunked(2).map { P(it[0], it[1]) }
        val lengths = pts.zipWithNext { a, b -> kotlin.math.hypot(b.x - a.x, b.y - a.y) }
        val total = lengths.sum()
        val out = List(MorphPlan.POINTS) { k ->
            var d = total * k / (MorphPlan.POINTS - 1)
            var i = 0
            while (i < lengths.size - 1 && d > lengths[i]) {
                d -= lengths[i]
                i++
            }
            val f = if (lengths[i] == 0f) 0f else (d / lengths[i]).coerceIn(0f, 1f)
            P(pts[i].x + (pts[i + 1].x - pts[i].x) * f, pts[i].y + (pts[i + 1].y - pts[i].y) * f)
        }
        return Stroke(out, closed = false)
    }

    private fun close(a: List<P>, b: List<P>) = a.indices.all { abs(a[it].x - b[it].x) < 0.01f && abs(a[it].y - b[it].y) < 0.01f }

    @Test
    fun `ends exactly on the target and starts on the source`() {
        val plus = listOf(line(5f, 12f, 19f, 12f), line(12f, 5f, 12f, 19f))
        val x = listOf(line(18f, 6f, 6f, 18f), line(6f, 6f, 18f, 18f))
        val plan = MorphPlan.plan(plus, x)
        val start = plan.at(0f).map { it.first }
        val end = plan.at(1f).map { it.first }
        assertTrue(start.all { s -> plus.any { close(it.points, s) || close(it.points.reversed(), s) } })
        assertTrue(end.all { e -> x.any { close(it.points, e) || close(it.points.reversed(), e) } })
    }

    @Test
    fun `a chevron pointing elsewhere turns instead of morphing`() {
        val down = listOf(line(6f, 9f, 12f, 15f, 18f, 9f))
        val right = listOf(line(9f, 18f, 15f, 12f, 9f, 6f))
        val plan = MorphPlan.plan(down, right)
        assertEquals(PI / 2, abs(plan.rotation).toDouble(), 0.05)
        // Halfway it is the same chevron, just turned by 45°: its arms keep their length.
        val mid = plan.at(0.5f).single().first
        val arm = kotlin.math.hypot(mid[0].x - mid[MorphPlan.POINTS / 2].x, mid[0].y - mid[MorphPlan.POINTS / 2].y)
        assertEquals(kotlin.math.hypot(6f, 6f), arm, 0.3f)
    }

    @Test
    fun `extra strokes grow from a point and fade in`() {
        val one = listOf(line(4f, 12f, 20f, 12f))
        val two = listOf(line(4f, 12f, 20f, 12f), line(12f, 4f, 12f, 20f))
        val plan = MorphPlan.plan(one, two)
        assertEquals(2, plan.from.size)
        val alphas = plan.at(0f).map { it.second }
        assertEquals(listOf(1f, 0f), alphas)
        assertEquals(listOf(1f, 1f), plan.at(1f).map { it.second })
    }
}
