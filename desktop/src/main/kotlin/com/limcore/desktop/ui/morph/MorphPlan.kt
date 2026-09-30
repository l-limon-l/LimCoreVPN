package com.limcore.desktop.ui.morph

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** A point in the icon's 24×24 viewport. */
data class P(val x: Float, val y: Float)

/** One stroke of an icon, resampled to [MorphPlan.POINTS] points evenly spaced along it. */
data class Stroke(val points: List<P>, val closed: Boolean) {
    val centroid: P get() = P(points.map { it.x }.average().toFloat(), points.map { it.y }.average().toFloat())
}

/**
 * How one icon turns into another: pairs of strokes (a stroke with no partner grows from,
 * or shrinks into, a point) and a rotation of the whole icon when the target is mostly
 * the source turned around its center (a chevron pointing elsewhere), found in closed
 * form like a 2D Procrustes fit.
 */
class MorphPlan(
    val from: List<Stroke>,
    val to: List<Stroke>,
    /** Radians the source turns by on the way; 0 for a plain morph. */
    val rotation: Float,
) {
    /** The source turned by the whole [rotation]. */
    private val fullyTurned: List<List<P>> = from.map { stroke ->
        val c = cos(rotation)
        val s = sin(rotation)
        stroke.points.map {
            val dx = it.x - CENTER
            val dy = it.y - CENTER
            P(CENTER + dx * c - dy * s, CENTER + dx * s + dy * c)
        }
    }

    /** Strokes at progress [t] (0…1, may overshoot a little with a spring); alpha per stroke. */
    fun at(t: Float): List<Pair<List<P>, Float>> {
        val angle = rotation * t
        val c = cos(angle)
        val s = sin(angle)
        return from.indices.map { i ->
            val a = from[i].points
            val b = to[i].points
            val full = fullyTurned[i]
            val points = a.indices.map { k ->
                // Turn the source around the center by t·rotation and add t of what the
                // full turn leaves over: a pure rotation keeps its shape all the way.
                val dx = a[k].x - CENTER
                val dy = a[k].y - CENTER
                val rx = CENTER + dx * c - dy * s
                val ry = CENTER + dx * s + dy * c
                P(rx + (b[k].x - full[k].x) * t, ry + (b[k].y - full[k].y) * t)
            }
            points to alpha(i, t)
        }
    }

    /** Strokes that appear or disappear fade with the progress. */
    private fun alpha(i: Int, t: Float): Float = when {
        from[i].isPoint() && !to[i].isPoint() -> t.coerceIn(0f, 1f)
        !from[i].isPoint() && to[i].isPoint() -> (1 - t).coerceIn(0f, 1f)
        else -> 1f
    }

    companion object {
        const val POINTS = 48
        private const val CENTER = 12f

        fun plan(a: List<Stroke>, b: List<Stroke>): MorphPlan {
            val count = maxOf(a.size, b.size)
            val remainingB = b.indices.toMutableList()
            val pairs = ArrayList<Pair<Stroke, Stroke>>()
            // Greedy matching by distance; strokes without a partner collapse to a point.
            val order = a.indices.sortedBy { i -> remainingB.minOfOrNull { j -> cost(a[i], b[j]) } ?: 0f }
            val matchedA = HashMap<Int, Int>()
            for (i in order) {
                val j = remainingB.minByOrNull { cost(a[i], b[it]) } ?: continue
                matchedA[i] = j
                remainingB.remove(j)
            }
            for (i in a.indices) {
                val j = matchedA[i]
                if (j == null) pairs += a[i] to point(a[i].centroid) else pairs += a[i] to align(a[i], b[j])
            }
            for (j in remainingB) pairs += point(b[j].centroid) to b[j]
            check(pairs.size == count)
            val from = pairs.map { it.first }
            val to = pairs.map { it.second }
            return MorphPlan(from, to, bestRotation(from, to))
        }

        /** A stroke that is a single point (for strokes that appear or vanish). */
        fun point(p: P) = Stroke(List(POINTS) { p }, closed = false)

        private fun Stroke.isPoint() = points.all { it == points[0] }

        private fun distance(a: List<P>, b: List<P>): Float =
            a.indices.sumOf { hypot((a[it].x - b[it].x).toDouble(), (a[it].y - b[it].y).toDouble()) }.toFloat() / a.size

        private fun cost(a: Stroke, b: Stroke) = distance(a.points, align(a, b).points)

        /** [b] reversed and/or (if closed) started elsewhere so its points follow [a]'s. */
        fun align(a: Stroke, b: Stroke): Stroke {
            val candidates = buildList {
                add(b.points)
                add(b.points.reversed())
                if (b.closed) {
                    val ring = b.points.dropLast(1)
                    for (shift in 1 until ring.size step 2) {
                        val rotated = ring.drop(shift) + ring.take(shift)
                        add(rotated + rotated.first())
                        val reversed = rotated.reversed()
                        add(reversed + reversed.first())
                    }
                }
            }
            // A candidate is good if it's close as it is or once turned around the center.
            return Stroke(candidates.minBy { minOf(distance(a.points, it), turnedDistance(a.points, it)) }, b.closed)
        }

        private fun angleBetween(a: List<P>, b: List<P>): Float {
            var cross = 0.0
            var dot = 0.0
            for (k in a.indices) {
                val ax = a[k].x - CENTER
                val ay = a[k].y - CENTER
                val bx = b[k].x - CENTER
                val by = b[k].y - CENTER
                cross += ax * by - ay * bx
                dot += ax * bx + ay * by
            }
            return atan2(cross, dot).toFloat()
        }

        private fun turn(points: List<P>, angle: Float): List<P> {
            val c = cos(angle)
            val s = sin(angle)
            return points.map {
                val dx = it.x - CENTER
                val dy = it.y - CENTER
                P(CENTER + dx * c - dy * s, CENTER + dx * s + dy * c)
            }
        }

        private fun turnedDistance(a: List<P>, b: List<P>) = distance(turn(a, angleBetween(a, b)), b)

        /**
         * The turn around the center that best maps [from] onto [to]; used only when it
         * explains most of the difference, otherwise a plain morph looks better.
         */
        private fun bestRotation(from: List<Stroke>, to: List<Stroke>): Float {
            val a = from.flatMap { it.points }
            val b = to.flatMap { it.points }
            val angle = angleBetween(a, b)
            if (kotlin.math.abs(angle) < 0.2f) return 0f
            return if (distance(turn(a, angle), b) < distance(a, b) * 0.35f) angle else 0f
        }
    }
}
