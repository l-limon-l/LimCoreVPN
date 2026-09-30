package com.limcore.desktop.ui.morph

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asSkiaPath
import org.jetbrains.skia.PathMeasure
import androidx.compose.ui.graphics.drawscope.Stroke as DrawStroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.limcore.desktop.ui.LucideIcons

/**
 * A Lucide icon that morphs into the next one it's given: strokes flow into each other
 * on a spring, a turned icon rotates (chevrons), extra strokes grow or shrink.
 */
@Composable
fun MorphIcon(
    icon: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
    tint: Color = LocalContentColor.current,
) {
    val target = remember(icon) { strokesOf(icon) }
    var plan by remember { mutableStateOf(MorphPlan.plan(target, target)) }
    // The icon the current plan leads to (plain holder: changing it shouldn't recompose).
    val planned = remember { arrayOf(target) }
    val progress = remember { Animatable(1f) }
    LaunchedEffect(target) {
        if (planned[0] === target) return@LaunchedEffect
        // Start from what is on screen now, even mid-animation.
        val visible = plan.at(progress.value).filter { it.second > 0.05f }.map { Stroke(it.first, closed = false) }
        plan = MorphPlan.plan(visible.ifEmpty { target }, target)
        planned[0] = target
        progress.snapTo(0f)
        progress.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow))
    }
    Canvas(
        modifier
            .size(size)
            .semantics { if (contentDescription != null) this.contentDescription = contentDescription },
    ) {
        val scale = this.size.minDimension / 24f
        val style = DrawStroke(width = 2f * scale, cap = StrokeCap.Round, join = StrokeJoin.Round)
        for ((points, alpha) in plan.at(progress.value)) {
            if (alpha <= 0.01f) continue
            val path = Path()
            points.forEachIndexed { k, p -> if (k == 0) path.moveTo(p.x * scale, p.y * scale) else path.lineTo(p.x * scale, p.y * scale) }
            drawPath(path, tint.copy(alpha = tint.alpha * alpha), style = style)
        }
    }
}

private val cache = HashMap<ImageVector, List<Stroke>>()

/** Strokes of a Lucide icon, each resampled evenly along its length. */
fun strokesOf(icon: ImageVector): List<Stroke> = cache.getOrPut(icon) {
    LucideIcons.pathsOf(icon).flatMap { d ->
        // Skia's PathMeasure walks every contour of a path (Android's does the same there).
        val measure = PathMeasure(PathParser().parsePathString(d).toPath().asSkiaPath(), false)
        buildList {
            do {
                val length = measure.length
                if (length <= 0f) {
                    // A dot such as "M12 12h.01": keep it as a point.
                    val pos = measure.getPosition(0f) ?: continue
                    add(MorphPlan.point(P(pos.x, pos.y)))
                    continue
                }
                val points = List(MorphPlan.POINTS) { k ->
                    val pos = measure.getPosition(length * k / (MorphPlan.POINTS - 1))
                    P(pos?.x ?: 0f, pos?.y ?: 0f)
                }
                add(Stroke(points, measure.isClosed))
            } while (measure.nextContour())
        }
    }
}
