package com.limcore.vpn.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Icon
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke as DrawStroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.ImageVector
import com.limcore.vpn.ui.morph.P
import com.limcore.vpn.ui.morph.Stroke
import com.limcore.vpn.ui.morph.strokesOf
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
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.limcore.vpn.app
import com.limcore.vpn.R
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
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

// The thinking emoji of the meme settings: 72 frames (1.2 s at 60 fps, with alpha; the
// 25 fps original with motion-interpolated frames between) in a 12 × 6 sheet of 192 px
// cells, res/drawable-nodpi/meme_think.webp.
private const val MEME_FRAMES = 72
private const val MEME_COLUMNS = 12
private const val MEME_PERIOD_MS = 1200

/** Geometry of [ThinkingOrb], kept free of Android so it can be tested. */
object OrbMath {
    /** A dot's resting place: latitude and longitude in radians. */
    class Base(val lat: Float, val lon: Float)

    /** Dot [index] on screen: x, y in sphere radii (y up) and depth from −1 (far) to 1 (near). */
    class Dot(val index: Int, val x: Float, val y: Float, val depth: Float)

    private val TILT = (24 * PI / 180).toFloat()
    private val GOLDEN_ANGLE = (PI * (3 - sqrt(5.0))).toFloat()

    /** Dots spread evenly over the sphere (a Fibonacci sphere). */
    fun sphere(count: Int): List<Base> = List(count) { i ->
        val y = 1 - 2 * (i + 0.5f) / count
        Base(asin(y), i * GOLDEN_ANGLE)
    }

    /**
     * For each dot, a point on the icon's strokes (spread evenly along their length) it
     * gathers into. Dots and points are paired in angle order around the center, so they
     * travel without crossing much.
     */
    fun iconTargets(strokes: List<Stroke>, base: List<Base>): List<P> {
        val segments = strokes.flatMap { it.points.zipWithNext() }
        val lengths = segments.map { (a, b) -> kotlin.math.hypot(b.x - a.x, b.y - a.y) }
        val total = lengths.sum().takeIf { it > 0f }
        val points = List(base.size) { k ->
            if (total == null) return@List strokes.firstOrNull()?.points?.firstOrNull() ?: P(12f, 12f)
            var d = total * k / base.size
            var i = 0
            while (i < lengths.size - 1 && d > lengths[i]) {
                d -= lengths[i]
                i++
            }
            val (a, b) = segments[i]
            val f = if (lengths[i] == 0f) 0f else d / lengths[i]
            P(a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f)
        }
        val rest = frame(base, 0f).sortedBy { it.index }
        val dotOrder = rest.indices.sortedBy { kotlin.math.atan2(-rest[it].y, rest[it].x) }
        val pointOrder = points.indices.sortedBy { kotlin.math.atan2(points[it].y - 12f, points[it].x - 12f) }
        val result = arrayOfNulls<P>(base.size)
        dotOrder.forEachIndexed { rank, dot -> result[dot] = points[pointOrder[rank]] }
        return result.map { it!! }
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
        return base.mapIndexed { index, b ->
            val lat = b.lat * (1 - s)
            val lon = b.lon - turn
            val x = cos(lat) * sin(lon)
            val y0 = sin(lat)
            val z0 = cos(lat) * cos(lon)
            // The axis leans away from the viewer, so the ring is seen slightly from below.
            Dot(index, x, y0 * ct + z0 * st, -y0 * st + z0 * ct)
        }.sortedBy { it.depth }
    }
}

/**
 * The orb morphing with an icon: [active] scatters the icon's strokes into the dots of a
 * turning orb; when it turns off the dots gather back into the icon. With no [icon] the
 * orb grows from, and shrinks into, its center.
 */
@Composable
fun OrbMorph(
    active: Boolean,
    icon: ImageVector?,
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
    /** Part of [size] the icon takes when it's shown. */
    iconFraction: Float = 0.75f,
    dots: Int = 72,
    dotScale: Float = 2f,
    color: Color = LocalContentColor.current,
    /** Meme settings: the thinking emoji (a GIF's frames) spins instead of the orb. */
    face: Boolean = LocalContext.current.app.settings.memePingFace.state.collectAsStateWithLifecycle().value,
) {
    val m by animateFloatAsState(
        if (active) 1f else 0f,
        tween(if (active) 650 else 550, easing = FastOutSlowInEasing),
        label = "orbMorph",
    )
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        if (active || m > 0f) {
            OrbMorphCanvas(m, icon, iconFraction, dots, dotScale, color, face)
        } else if (icon != null) {
            Icon(icon, null, Modifier.size(size * iconFraction), tint = color)
        }
    }
}

@Composable
private fun OrbMorphCanvas(m: Float, icon: ImageVector?, iconFraction: Float, dots: Int, dotScale: Float, color: Color, face: Boolean) {
    val base = remember(dots) { OrbMath.sphere(dots) }
    val sprite = if (face) ImageBitmap.imageResource(R.drawable.meme_think) else null
    val tint = if (face) memeColorFilter() else null
    val frame by rememberInfiniteTransition(label = "memeFrames").animateFloat(
        initialValue = 0f,
        targetValue = MEME_FRAMES.toFloat(),
        animationSpec = infiniteRepeatable(tween(MEME_PERIOD_MS, easing = LinearEasing), RepeatMode.Restart),
        label = "frame",
    )
    val targets = remember(icon, dots) { icon?.let { OrbMath.iconTargets(strokesOf(it), base) } }
    val phase by rememberInfiniteTransition(label = "orbMorphSpin").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(ORB_PERIOD_MS, easing = LinearEasing), RepeatMode.Restart),
        label = "phase",
    )
    Canvas(Modifier.fillMaxSize()) {
        val side = this.size.minDimension
        val radius = side * 0.41f
        val center = Offset(this.size.width / 2, this.size.height / 2)
        val iconSide = side * iconFraction
        val iconOrigin = Offset(center.x - iconSide / 2, center.y - iconSide / 2)
        val unit = iconSide / 24f
        val strokeWidth = 2f * unit
        // The crisp icon fades out as its strokes break into dots.
        if (icon != null && m < 0.6f) {
            val iconAlpha = (1 - m / 0.6f).let { it * it }
            translate(iconOrigin.x, iconOrigin.y) {
                strokesOf(icon).forEach { stroke ->
                    val path = Path()
                    stroke.points.forEachIndexed { k, p ->
                        if (k == 0) path.moveTo(p.x * unit, p.y * unit) else path.lineTo(p.x * unit, p.y * unit)
                    }
                    drawPath(
                        path,
                        color.copy(alpha = color.alpha * iconAlpha),
                        style = DrawStroke(strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                }
            }
        }
        if (sprite != null) {
            // The emoji grows in as the icon fades and spins at the GIF's own pace.
            val k = (m.coerceIn(0f, 1f) * (2 - m.coerceIn(0f, 1f)))
            val cell = sprite.width / MEME_COLUMNS
            val index = frame.toInt().coerceIn(0, MEME_FRAMES - 1)
            val drawn = (side * k).toInt()
            if (drawn > 0) {
                drawImage(
                    sprite,
                    srcOffset = IntOffset((index % MEME_COLUMNS) * cell, (index / MEME_COLUMNS) * cell),
                    srcSize = IntSize(cell, cell),
                    dstOffset = IntOffset((center.x - drawn / 2f).toInt(), (center.y - drawn / 2f).toInt()),
                    dstSize = IntSize(drawn, drawn),
                    alpha = k,
                    colorFilter = tint,
                    filterQuality = FilterQuality.Medium,
                )
            }
            return@Canvas
        }
        val frame = OrbMath.frame(base, phase)
        for (dot in frame) {
            val orbX = center.x + dot.x * radius
            val orbY = center.y - dot.y * radius
            val orbDiameter = radius * 0.049f * (1 + 0.785f * dot.depth) * dotScale
            val orbAlpha = 0.9f * (0.49f + 0.45f * dot.depth)
            val target = targets?.get(dot.index)
            val fromX = target?.let { iconOrigin.x + it.x * unit } ?: center.x
            val fromY = target?.let { iconOrigin.y + it.y * unit } ?: center.y
            val fromDiameter = if (target != null) strokeWidth else 0f
            val x = fromX + (orbX - fromX) * m
            val y = fromY + (orbY - fromY) * m
            val diameter = fromDiameter + (orbDiameter - fromDiameter) * m
            val alpha = 1f + (orbAlpha - 1f) * m
            if (diameter <= 0f || alpha <= 0.01f) continue
            drawCircle(color.copy(alpha = color.alpha * alpha.coerceIn(0f, 1f)), diameter / 2, Offset(x, y))
        }
    }
}
