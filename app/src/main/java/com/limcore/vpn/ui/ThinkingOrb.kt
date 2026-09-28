package com.limcore.vpn.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A "thinking" orb (the Converge style): dots spread evenly over a slowly turning sphere
 * slide down their meridians into one ring on the equator, hold, and spread back. Near
 * dots are bigger and solid, far ones small and faint. Used while delays are measured.
 */
@Composable
fun ThinkingOrb(
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
    dots: Int = 144,
    /** Multiplies the dot size; small orbs need bigger dots to read. */
    dotScale: Float = 1f,
    color: Color = LocalContentColor.current,
    periodMillis: Int = ORB_PERIOD_MS,
) {
    val base = remember(dots) { OrbMath.sphere(dots) }
    val phase by rememberInfiniteTransition(label = "orb").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(periodMillis, easing = LinearEasing), RepeatMode.Restart),
        label = "phase",
    )
    Canvas(modifier.size(size)) {
        val radius = this.size.minDimension * 0.41f
        val center = Offset(this.size.width / 2, this.size.height / 2)
        for (dot in OrbMath.frame(base, phase)) {
            val diameter = radius * 0.049f * (1 + 0.785f * dot.depth) * dotScale
            val alpha = 0.9f * (0.49f + 0.45f * dot.depth)
            if (alpha <= 0.01f || diameter <= 0f) continue
            drawCircle(
                color = color.copy(alpha = color.alpha * alpha.coerceIn(0f, 1f)),
                radius = diameter / 2,
                center = Offset(center.x + dot.x * radius, center.y - dot.y * radius),
            )
        }
    }
}

const val ORB_PERIOD_MS = 4800

/** Geometry of [ThinkingOrb], kept free of Android so it can be tested. */
object OrbMath {
    /** A dot's resting place: latitude and longitude in radians. */
    class Base(val lat: Float, val lon: Float)

    /** A dot on screen: x, y in sphere radii (y up) and depth from −1 (far) to 1 (near). */
    class Dot(val x: Float, val y: Float, val depth: Float)

    private val TILT = (24 * PI / 180).toFloat()
    private val GOLDEN_ANGLE = (PI * (3 - sqrt(5.0))).toFloat()

    /** Dots spread evenly over the sphere (a Fibonacci sphere). */
    fun sphere(count: Int): List<Base> = List(count) { i ->
        val y = 1 - 2 * (i + 0.5f) / count
        Base(asin(y), i * GOLDEN_ANGLE)
    }

    /** How far the dots have slid to the equator: 0 on the sphere, 1 in the ring. */
    fun squeeze(phase: Float): Float {
        val q = if (phase < 0.5f) phase else 1 - phase
        val x = (q / 0.44f).coerceIn(0f, 1f)
        return x * x * (3 - 2 * x)
    }

    /** Dots at [phase] (0…1 of the cycle), far ones first so near ones are drawn on top. */
    fun frame(base: List<Base>, phase: Float): List<Dot> {
        val s = squeeze(phase)
        val turn = 2 * PI.toFloat() * phase
        val ct = cos(TILT)
        val st = sin(TILT)
        return base.map { b ->
            val lat = b.lat * (1 - s)
            val lon = b.lon - turn
            val x = cos(lat) * sin(lon)
            val y0 = sin(lat)
            val z0 = cos(lat) * cos(lon)
            // The axis leans away from the viewer, so the ring is seen slightly from below.
            Dot(x, y0 * ct + z0 * st, -y0 * st + z0 * ct)
        }.sortedBy { it.depth }
    }
}
