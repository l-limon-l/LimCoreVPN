package com.limcore.vpn.meme

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * The meme emoji of Settings → Meme settings as vector scenes: every frame is built from
 * shapes in model units, each painted in one colour role, so the colours are the user's to
 * choose and the motion is computed for every display frame instead of read from a sprite.
 * Plain Kotlin (no Android), so unit tests can render frames and check them.
 *
 * Artwork: the thinking face and the sign-of-the-horns hand are Twemoji's
 * (https://github.com/jdecked/twemoji, graphics CC-BY 4.0, © Twitter, Inc. and other contributors).
 * The face with sunglasses is LimCore's own drawing after the 3D clip the app used before.
 */

/** What a shape is painted with; the user picks a colour per role. */
enum class MemeRole { FACE, DETAILS, HAND, GLASSES, GLOVE }

/** Radial shading: the role's colour at ([cx], [cy]) turning into [edgeTone] at [radius]. */
class MemeGradient(val cx: Float, val cy: Float, val radius: Float, val edgeTone: Float)

/**
 * One shape. [contours] hold x, y pairs in model units. [tone] darkens the role's colour
 * towards black (negative) or lightens it towards white (positive).
 */
sealed class MemeShape(val contours: List<FloatArray>, val role: MemeRole, val tone: Float, val alpha: Float)

class MemeFill(
    contours: List<FloatArray>,
    role: MemeRole,
    tone: Float = 0f,
    alpha: Float = 1f,
    val evenOdd: Boolean = false,
    val gradient: MemeGradient? = null,
) : MemeShape(contours, role, tone, alpha)

/** Open polylines drawn with round caps and joins. */
class MemeStroke(
    contours: List<FloatArray>,
    role: MemeRole,
    val width: Float,
    tone: Float = 0f,
    alpha: Float = 1f,
) : MemeShape(contours, role, tone, alpha)

/** A frame: shapes in painting order inside a [box] × [box] square. */
class MemeFrame(val box: Float, val shapes: List<MemeShape>)

/** Flattens SVG path data (M L H V C S Q Z, absolute and relative) into polylines. */
object SvgPath {
    private val token = Regex("[MmLlHhVvCcSsQqZz]|[-+]?(?:\\d*\\.\\d+|\\d+\\.?\\d*)(?:[eE][-+]?\\d+)?")

    fun parse(d: String, segments: Int = 16): List<FloatArray> {
        val tokens = token.findAll(d).map { it.value }.toList()
        val contours = mutableListOf<FloatArray>()
        var points = ArrayList<Float>()
        var x = 0f
        var y = 0f
        var startX = 0f
        var startY = 0f
        var lastCx = 0f
        var lastCy = 0f
        var command = 'M'
        var i = 0
        fun number(): Float = tokens[i++].toFloat()
        fun flush() {
            if (points.size >= 4) contours += points.toFloatArray()
            points = ArrayList()
        }
        fun point(px: Float, py: Float) {
            points += px
            points += py
        }
        fun cubic(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
            for (k in 1..segments) {
                val t = k / segments.toFloat()
                val u = 1 - t
                point(
                    u * u * u * x + 3 * u * u * t * x1 + 3 * u * t * t * x2 + t * t * t * x3,
                    u * u * u * y + 3 * u * u * t * y1 + 3 * u * t * t * y2 + t * t * t * y3,
                )
            }
            lastCx = x2
            lastCy = y2
            x = x3
            y = y3
        }
        while (i < tokens.size) {
            if (tokens[i][0].isLetter()) command = tokens[i++][0]
            val relative = command.isLowerCase()
            val ox = if (relative) x else 0f
            val oy = if (relative) y else 0f
            when (command.uppercaseChar()) {
                'M' -> {
                    flush()
                    x = ox + number()
                    y = oy + number()
                    startX = x
                    startY = y
                    point(x, y)
                    // Further pairs after a moveto are linetos.
                    command = if (relative) 'l' else 'L'
                }
                'L' -> {
                    x = ox + number()
                    y = oy + number()
                    point(x, y)
                }
                'H' -> {
                    x = ox + number()
                    point(x, y)
                }
                'V' -> {
                    y = oy + number()
                    point(x, y)
                }
                'C' -> {
                    val x1 = ox + number()
                    val y1 = oy + number()
                    val x2 = ox + number()
                    val y2 = oy + number()
                    cubic(x1, y1, x2, y2, ox + number(), oy + number())
                    continue
                }
                'S' -> {
                    val x1 = 2 * x - lastCx
                    val y1 = 2 * y - lastCy
                    val x2 = ox + number()
                    val y2 = oy + number()
                    cubic(x1, y1, x2, y2, ox + number(), oy + number())
                    continue
                }
                'Q' -> {
                    val qx = ox + number()
                    val qy = oy + number()
                    val ex = ox + number()
                    val ey = oy + number()
                    cubic(x + 2f / 3 * (qx - x), y + 2f / 3 * (qy - y), ex + 2f / 3 * (qx - ex), ey + 2f / 3 * (qy - ey), ex, ey)
                    continue
                }
                'Z' -> {
                    flush()
                    x = startX
                    y = startY
                }
                else -> error("Unsupported path command $command")
            }
            // A cubic keeps its control point for S; anything else resets it.
            lastCx = x
            lastCy = y
        }
        flush()
        return contours
    }

    fun ellipse(cx: Float, cy: Float, rx: Float, ry: Float, points: Int = 72): FloatArray =
        FloatArray(points * 2) { k ->
            val a = 2 * PI * (k / 2) / points
            if (k % 2 == 0) cx + rx * cos(a).toFloat() else cy + ry * sin(a).toFloat()
        }
}

private fun List<FloatArray>.mapPoints(f: (Float, Float, FloatArray, Int) -> Unit): List<FloatArray> = map { c ->
    val out = FloatArray(c.size)
    for (k in c.indices step 2) f(c[k], c[k + 1], out, k)
    out
}

/** Turns all points by [degrees] around ([px], [py]) and moves them by ([dx], [dy]). */
private fun List<FloatArray>.rotated(degrees: Float, px: Float, py: Float, dx: Float = 0f, dy: Float = 0f): List<FloatArray> {
    val a = degrees * PI.toFloat() / 180f
    val c = cos(a)
    val s = sin(a)
    return mapPoints { x, y, out, k ->
        out[k] = px + (x - px) * c - (y - py) * s + dx
        out[k + 1] = py + (x - px) * s + (y - py) * c + dy
    }
}

/**
 * 🤔 turning on its vertical axis, as in the meme: the face is a ball carrying copies of the
 * emoji [Params.turn] degrees apart, and one loop turns it by that much, so the next copy
 * takes the place of the first and the loop is seamless. Eyes, brows and mouth lie on the
 * ball's surface; each copy's hand is a solid lying on an upright cylinder round it, so it
 * slides across with the face, narrows to an upright edge at the side and passes behind. [Params] were fitted to the original GIF's frames
 * (MemeFitTest).
 */
object ThinkingMeme {
    /** One loop, as long as the original GIF's. */
    const val PERIOD_MS = 1200

    data class Params(
        /** Degrees the ball turns in one loop, also the angle between neighbouring copies; divides 360. */
        val turn: Float = 180f,
        /** Angle of the first copy at the start of the loop. */
        val phase: Float = 0f,
        /** Radius of the cylinder the hand lies on and the hand's thickness, in face radii. */
        val handRadius: Float = 1.25f,
        val handThickness: Float = 0.08f,
        /** Size and place of the picture in the box (1, 0, 0: Twemoji's own, 2 units in). */
        val scale: Float = 1f,
        val dx: Float = 0f,
        val dy: Float = 0f,
    )

    /** Fitted to the original GIF (MemeFitTest). */
    val DEFAULT = Params(turn = 120f, phase = 1f, handRadius = 1.05f, handThickness = 0.18f, scale = 0.99f, dx = 0f, dy = -0.5f)

    private const val BOX = 40f
    // Twemoji 1f914 in its 36-unit viewbox; the box adds 2 units round it.
    private const val SHIFT = 2f
    private const val CX = 18f
    private const val CY = 17.018f
    private const val R = 17f
    /** Slices that make up the hand's thickness. */
    private const val HAND_SLICES = 10

    private val features: List<FloatArray> = buildList {
        addAll(SvgPath.parse("M14.524 21.036c-.145-.116-.258-.274-.312-.464-.134-.46.13-.918.59-1.021 4.528-1.021 7.577 1.363 7.706 1.465.384.306.459.845.173 1.205-.286.358-.828.401-1.211.097-.11-.084-2.523-1.923-6.182-1.098-.274.061-.554-.016-.764-.184z"))
        add(SvgPath.ellipse(13.119f, 11.174f, 2.125f, 2.656f))
        add(SvgPath.ellipse(24.375f, 12.236f, 2.125f, 2.656f))
        addAll(SvgPath.parse("M9.296 6.351c-.164-.088-.303-.224-.391-.399-.216-.428-.04-.927.393-1.112 4.266-1.831 7.699-.043 7.843.034.433.231.608.747.391 1.154-.216.405-.74.546-1.173.318-.123-.063-2.832-1.432-6.278.047-.257.109-.547.085-.785-.042zm12.135 3.75c-.156-.098-.286-.243-.362-.424-.187-.442.023-.927.468-1.084 4.381-1.536 7.685.48 7.823.567.415.26.555.787.312 1.178-.242.39-.776.495-1.191.238-.12-.072-2.727-1.621-6.267-.379-.266.091-.553.046-.783-.096z"))
    }

    private val hand: List<FloatArray> = SvgPath.parse(
        "M17.276 35.149s1.265-.411 1.429-1.352c.173-.972-.624-1.167-.624-1.167s1.041-.208 1.172-1.376c.123-1.101-.861-1.363-.861-1.363s.97-.4 1.016-1.539c.038-.959-.995-1.428-.995-1.428s5.038-1.221 5.556-1.341c.516-.12 1.32-.615 1.069-1.694-.249-1.08-1.204-1.118-1.697-1.003-.494.115-6.744 1.566-8.9 2.068l-1.439.334c-.54.127-.785-.11-.404-.512.508-.536.833-1.129.946-2.113.119-1.035-.232-2.313-.433-2.809-.374-.921-1.005-1.649-1.734-1.899-1.137-.39-1.945.321-1.542 1.561.604 1.854.208 3.375-.833 4.293-2.449 2.157-3.588 3.695-2.83 6.973.828 3.575 4.377 5.876 7.952 5.048l3.152-.681z",
    )
    private val handCenter: Pair<Float, Float> = hand.flatMap { c -> c.indices.filter { it % 2 == 0 }.map { c[it] } }.average().toFloat() to
        hand.flatMap { c -> c.indices.filter { it % 2 == 1 }.map { c[it] } }.average().toFloat()

    private val ballShape = SvgPath.ellipse(CX, CY, R, R, 120)

    /** The frame [t] of the way through the loop (0 ≤ t < 1). */
    fun frame(t: Float, params: Params = DEFAULT): MemeFrame {
        val p = params
        val turn = p.turn * PI.toFloat() / 180f
        // Features travel right to left, like the original.
        val first = p.phase * PI.toFloat() / 180f - turn * t
        val behind = mutableListOf<MemeShape>()
        val front = mutableListOf<MemeShape>()
        val surface = mutableListOf<FloatArray>()
        // One copy every [Params.turn] degrees round the ball (the turn divides a full circle).
        val copies = (0 until (360f / p.turn).roundToInt().coerceAtLeast(1)).map { first + it * turn }
        for (angle in copies) {
            surface += onBall(angle)
            // The hand is solid: slices from the far skin to the near one, the near skin in the
            // hand's colour and the side wall behind it a little darker, so its edge reads as depth.
            val outer = p.handRadius
            val inner = p.handRadius - p.handThickness
            val facing = cos(longitude(handCenter.first, handCenter.second, outer) + angle) >= 0
            val layers = (0..HAND_SLICES).map { k ->
                val f = k / HAND_SLICES.toFloat()
                val radius = if (facing) inner + (outer - inner) * f else outer - (outer - inner) * f
                MemeFill(onHandBall(angle, radius, outer), MemeRole.HAND, tone = if (k == HAND_SLICES) 0f else -0.16f + 0.06f * f)
            }
            if (facing) front += layers else behind += layers
        }
        val shapes = behind + MemeFill(listOf(ballShape.copyOf()), MemeRole.FACE) + MemeFill(surface, MemeRole.DETAILS) + front
        // Place the picture: scaled about the ball's centre, moved, and set into the box.
        shapes.forEach { shape ->
            shape.contours.forEach { c ->
                for (k in c.indices step 2) {
                    c[k] = SHIFT + p.dx + CX + (c[k] - CX) * p.scale
                    c[k + 1] = SHIFT + p.dy + CY + (c[k + 1] - CY) * p.scale
                }
            }
        }
        return MemeFrame(BOX, shapes)
    }

    /** Eyes, brows and mouth turned by [angle] on the ball; what's behind it is left out. */
    private fun onBall(angle: Float): List<FloatArray> = features.mapNotNull { contour ->
        var visible = false
        val out = FloatArray(contour.size)
        for (k in contour.indices step 2) {
            var u = (contour[k] - CX) / R
            val v = ((contour[k + 1] - CY) / R).coerceIn(-0.999f, 0.999f)
            val ring = sqrt(1 - v * v)
            u = u.coerceIn(-ring, ring)
            val lon = asin((u / ring).coerceIn(-1f, 1f)) + angle
            val x = if (cos(lon) >= 0) {
                visible = true
                sin(lon)
            } else {
                // Points past the rim stay on it, so a feature half round the side is cut there.
                sign(sin(lon))
            }
            out[k] = CX + R * ring * x
            out[k + 1] = contour[k + 1]
        }
        out.takeIf { visible }
    }

    /** Longitude of the picture's point at [x] on an upright cylinder of [radius] face radii. */
    @Suppress("UNUSED_PARAMETER")
    private fun longitude(x: Float, y: Float, radius: Float): Float =
        asin(((x - CX) / (R * radius)).coerceIn(-1f, 1f))

    /**
     * The hand laid on an upright cylinder of [mapRadius] face radii round the ball, shown at
     * [radius] (its outer skin, or a slice further in), turned by [angle]: seen side-on it
     * narrows to an upright edge, as in the original.
     */
    private fun onHandBall(angle: Float, radius: Float, mapRadius: Float): List<FloatArray> = hand.mapPoints { x, y, out, k ->
        out[k] = CX + R * radius * sin(longitude(x, y, mapRadius) + angle)
        out[k + 1] = y
    }
}

/**
 * 😎 with the sign of the horns, after the 3D clip the app used before: an egg-shaped shaded
 * head with a dark rim, short thick brows, wide dark glasses under a heavy top bar, a thin smirk
 * and a grey glove beside the head. Proportions were measured on the clip's frames (100 units
 * = one 100 px frame); the head rocks on its neck and the glove waves, as in the clip.
 */
object CoolMeme {
    /** One rock of the head, as long as the original clip (13 frames at 25 fps). */
    const val PERIOD_MS = 520

    private const val BOX = 100f
    private const val NECK_X = 41f
    private const val NECK_Y = 97f

    private val head = listOf(SvgPath.ellipse(41f, 57f, 39.5f, 42f, 140))
    private val cheeks = listOf(SvgPath.ellipse(35f, 31.5f, 9.5f, 4.5f), SvgPath.ellipse(60f, 31f, 8.5f, 4.5f))
    private val brows = SvgPath.parse("M28.5 22.8 L39.5 22.8 M56 22.6 L64.5 23.8")
    private val frameBar = SvgPath.parse("M2.5 40.5 C18 38 58 37.2 79 39.3")
    private val hinge = SvgPath.parse("M2.4 40 L3 50")
    private val rims = listOf(SvgPath.ellipse(35.5f, 48.5f, 15.5f, 12.8f), SvgPath.ellipse(62.8f, 48.2f, 13.8f, 12.8f))
    private val lenses = listOf(SvgPath.ellipse(35.5f, 49.2f, 13.4f, 10.9f), SvgPath.ellipse(62.8f, 48.9f, 11.8f, 10.9f))
    private val reflections = listOf(SvgPath.ellipse(35.5f, 49.2f, 10f, 8f), SvgPath.ellipse(62.8f, 48.9f, 8.8f, 8f))
    private val mouth = SvgPath.parse("M16.5 63.5 C26 70 38 74 48 73.6 C58 73.2 68 66.5 75.5 59 M16.8 64 Q15.6 62.6 17.2 61.4")

    // Twemoji 1f918, the size and lean of the clip's glove.
    private const val GLOVE_SCALE = 0.82f
    private const val GLOVE_LEAN = 28f
    private const val WRIST_X = 83.5f
    private const val WRIST_Y = 28.5f
    private fun glove(d: String): List<FloatArray> = SvgPath.parse(d).mapPoints { x, y, out, k ->
        out[k] = WRIST_X + (x - 19f) * GLOVE_SCALE
        out[k + 1] = WRIST_Y + (y - 36f) * GLOVE_SCALE
    }
    private val gloveBack = glove("M18 32.625l-8.146-7.583L11 17c0-.811.485-1.507 1.18-1.82L16 16c0-.811.485-1.507 1.18-1.82l3.716.799L21 15V6c0-.811.485-1.507 1.18-1.82l3.612 13.66L26 18c.922 0 1.723 2 1.723 2l.002.015L18 32.625z")
    private val gloveFront = glove(
        "M16 18.778c-.609.549-1 1.336-1 2.222 0 .753.287 1.433.745 1.959C15.404 23.576 14.755 24 14 24c-1.104 0-2-.896-2-2v-6c0-.293.067-.569.18-.82.313-.695 1.009-1.18 1.82-1.18 1.104 0 2 .896 2 2v2.778z" +
            "M7 8c0-1.104.896-2 2-2s2 .896 2 2v14c0 .839.378 1.659.999 2.221 1.168.96 2.843 1.043 4-.002.202-.184.384-.387.53-.618l-.003-.003C16.727 23.713 17 24 18 24h2.537c-1.809 1.365-3.037 3.99-3.037 7 0 .276.224.5.5.5s.5-.224.5-.5c0-3.859 2.187-7 4.875-7 .713.079.847-1 .125-1H18c-1.104 0-2-.896-2-2s.896-2 2-2h8c.968 0 1.481.596 1.725 1.015.126.217.185.389.188.4L29 24c.103.335.479 1.871.411 2.191C29.411 31 24.715 36 19 36c-6.537 0-12-5.25-12-12 .008.007 0-16 0-16z" +
            "M21 18h-3c-.352 0-.685.072-1 .184V15c0-.293.067-.569.18-.82.313-.695 1.009-1.18 1.82-1.18 1.104 0 2 .896 2 2v3zm1 0V5c0-.293.067-.569.18-.82C22.493 3.485 23.189 3 24 3c1.104 0 2 .896 2 2v13h-4z",
    )

    fun frame(t: Float): MemeFrame {
        val beat = (2 * PI * t).toFloat()
        val roll = 2.5f * sin(beat)
        val bob = 0.6f * cos(2 * beat)
        val wave = GLOVE_LEAN + 6f * sin(beat + 0.9f)
        fun headPart(c: List<FloatArray>) = c.rotated(roll, NECK_X, NECK_Y, dy = bob)
        fun gloved(c: List<FloatArray>) = c.rotated(wave, WRIST_X, WRIST_Y, dy = bob * 1.4f)
        // Light from the upper left; it moves with the head.
        val light = headPart(listOf(floatArrayOf(36f, 36f)))[0]
        val lensLight = headPart(listOf(floatArrayOf(35.5f, 44f), floatArrayOf(62.8f, 43.5f)))
        return MemeFrame(
            BOX,
            listOf(
                MemeFill(gloved(gloveBack), MemeRole.GLOVE, tone = -0.35f),
                MemeFill(gloved(gloveFront), MemeRole.GLOVE, gradient = MemeGradient(WRIST_X + 4f, 6f, 30f, -0.3f)),
                MemeFill(headPart(head), MemeRole.FACE, tone = -0.08f, gradient = MemeGradient(light[0], light[1], 78f, -0.42f)),
                MemeStroke(headPart(head.map { it + it.copyOfRange(0, 2) }), MemeRole.FACE, width = 1.3f, tone = -0.7f, alpha = 0.85f),
                MemeFill(headPart(cheeks), MemeRole.FACE, tone = 0.08f, alpha = 0.3f),
                MemeStroke(headPart(brows), MemeRole.DETAILS, width = 4.6f, tone = -0.25f),
                MemeStroke(headPart(brows), MemeRole.DETAILS, width = 3.2f, tone = 0.12f),
                MemeStroke(headPart(mouth), MemeRole.DETAILS, width = 1.9f, tone = -0.15f, alpha = 0.9f),
                MemeStroke(headPart(hinge), MemeRole.GLASSES, width = 3.6f),
                MemeFill(headPart(rims), MemeRole.GLASSES),
                MemeStroke(headPart(frameBar), MemeRole.GLASSES, width = 5.6f),
                MemeFill(headPart(lenses.subList(0, 1)), MemeRole.GLASSES, tone = 0.1f, gradient = MemeGradient(lensLight[0][0], lensLight[0][1], 12f, -0.15f)),
                MemeFill(headPart(lenses.subList(1, 2)), MemeRole.GLASSES, tone = 0.1f, gradient = MemeGradient(lensLight[1][0], lensLight[1][1], 12f, -0.15f)),
                MemeStroke(headPart(reflections.map { it + it.copyOfRange(0, 2) }), MemeRole.GLASSES, width = 0.8f, tone = 0.22f, alpha = 0.35f),
            ),
        )
    }
}

/** How far into a loop of [periodMs] the clock [millis] is. */
fun memePhase(millis: Long, periodMs: Int): Float = (millis % periodMs) / periodMs.toFloat()

/** A colour (ARGB) per [MemeRole]. */
data class MemeColors(val face: Int, val details: Int, val hand: Int, val glasses: Int, val glove: Int) {
    operator fun get(role: MemeRole): Int = when (role) {
        MemeRole.FACE -> face
        MemeRole.DETAILS -> details
        MemeRole.HAND -> hand
        MemeRole.GLASSES -> glasses
        MemeRole.GLOVE -> glove
    }

    fun with(role: MemeRole, color: Int): MemeColors = when (role) {
        MemeRole.FACE -> copy(face = color)
        MemeRole.DETAILS -> copy(details = color)
        MemeRole.HAND -> copy(hand = color)
        MemeRole.GLASSES -> copy(glasses = color)
        MemeRole.GLOVE -> copy(glove = color)
    }

    /** "face,details,hand,glasses,glove" as #AARRGGBB, for settings. */
    fun encode(): String = MemeRole.entries.joinToString(",") { "#%08X".format(this[it]) }

    companion object {
        fun decode(text: String): MemeColors? = runCatching {
            val values = text.split(",").map { it.trim().removePrefix("#").toLong(16).toInt() }
            if (values.size != MemeRole.entries.size) return null
            MemeRole.entries.foldIndexed(ORIGINAL) { i, colors, role -> colors.with(role, values[i]) }
        }.getOrNull()

        /** The original pictures' colours (Twemoji's yellow, brown and orange). */
        val ORIGINAL = MemeColors(
            face = 0xFFFFCB4C.toInt(),
            details = 0xFF65471B.toInt(),
            hand = 0xFFF19020.toInt(),
            glasses = 0xFF111A24.toInt(),
            glove = 0xFFD2D2D2.toInt(),
        )
    }
}

/** [argb] mixed towards black (negative [tone]) or white (positive), alpha kept. */
fun memeTone(argb: Int, tone: Float): Int {
    if (tone == 0f) return argb
    val target = if (tone < 0) 0 else 255
    val k = kotlin.math.abs(tone).coerceAtMost(1f)
    fun mix(shift: Int): Int {
        val c = (argb shr shift) and 0xFF
        return (c + (target - c) * k).toInt().coerceIn(0, 255) shl shift
    }
    return (argb and 0xFF000000.toInt()) or mix(16) or mix(8) or mix(0)
}
