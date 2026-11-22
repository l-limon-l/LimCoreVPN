package com.limcore.vpn.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.limcore.vpn.app
import com.limcore.vpn.data.MemeFaceColor
import com.limcore.vpn.meme.MemeColors
import com.limcore.vpn.meme.MemeFill
import com.limcore.vpn.meme.MemeFrame
import com.limcore.vpn.meme.MemeStroke
import com.limcore.vpn.meme.memeTone

/** The meme emoji's colours from Settings → Meme settings. */
@Composable
fun memeColors(): MemeColors {
    val settings = LocalContext.current.app.settings
    val mode by settings.memeFaceColor.state.collectAsStateWithLifecycle()
    val custom by settings.memeColors.state.collectAsStateWithLifecycle()
    val scheme = MaterialTheme.colorScheme
    return when (mode) {
        MemeFaceColor.ORIGINAL -> MemeColors.ORIGINAL
        MemeFaceColor.THEME -> remember(scheme) { themeMemeColors(scheme) }
        MemeFaceColor.CUSTOM -> custom
    }
}

/**
 * The emoji in the theme's colours, as Material tones them: the face in the accent, eyes, brows
 * and mouth in the colour drawn on the accent, the hand a deeper tone of the face.
 */
fun themeMemeColors(scheme: ColorScheme): MemeColors = MemeColors(
    face = scheme.primary.toArgb(),
    details = scheme.onPrimary.toArgb(),
    hand = lerp(scheme.primary, scheme.onPrimary, 0.3f).toArgb(),
    glasses = lerp(scheme.onPrimary, Color.Black, 0.35f).toArgb(),
    glove = lerp(scheme.onSurface, scheme.primary, 0.25f).toArgb(),
)

/**
 * Paints [frame] centred in this draw scope, its box scaled to the smaller side. With [alpha]
 * below 1 the whole picture fades as one layer, so overlapping parts don't show through.
 */
fun DrawScope.drawMeme(frame: MemeFrame, colors: MemeColors, alpha: Float = 1f) {
    val side = size.minDimension
    val unit = side / frame.box
    val left = (size.width - side) / 2
    val top = (size.height - side) / 2
    val layered = alpha < 1f
    if (layered) {
        drawIntoCanvas {
            it.saveLayer(Rect(left, top, left + side, top + side), Paint().apply { this.alpha = alpha.coerceIn(0f, 1f) })
        }
    }
    translate(left, top) {
        frame.shapes.forEach { shape ->
            val path = Path()
            shape.contours.forEach { c ->
                path.moveTo(c[0] * unit, c[1] * unit)
                for (i in 2 until c.size step 2) path.lineTo(c[i] * unit, c[i + 1] * unit)
                if (shape is MemeFill) path.close()
            }
            val color = Color(memeTone(colors[shape.role], shape.tone))
            when (shape) {
                is MemeFill -> {
                    if (shape.evenOdd) path.fillType = PathFillType.EvenOdd
                    val gradient = shape.gradient
                    if (gradient == null) {
                        drawPath(path, color, alpha = shape.alpha)
                    } else {
                        drawPath(
                            path,
                            Brush.radialGradient(
                                listOf(color, Color(memeTone(colors[shape.role], gradient.edgeTone))),
                                center = Offset(gradient.cx * unit, gradient.cy * unit),
                                radius = gradient.radius * unit,
                            ),
                            alpha = shape.alpha,
                        )
                    }
                }
                is MemeStroke -> drawPath(
                    path,
                    color,
                    alpha = shape.alpha,
                    style = Stroke(shape.width * unit, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
        }
    }
    if (layered) drawIntoCanvas { it.restore() }
}
