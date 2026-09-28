package com.limcore.vpn.ui

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy as LayerCompositing
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.ceil

/**
 * Softens the top edge of a scrolling list: what passes under it goes blurry (Android 12+)
 * and fades out instead of being cut off sharply. [amount] (0…1) brings the effect in,
 * e.g. only once the list is scrolled.
 */
@Composable
fun Modifier.softTopEdge(amount: Float, height: Dp = 44.dp, blur: Dp = 10.dp): Modifier {
    val content = rememberGraphicsLayer()
    val blurred = rememberGraphicsLayer()
    val canBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    return graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen).drawWithContent {
        val edge = height.toPx() * amount
        if (edge < 1f) {
            drawContent()
            return@drawWithContent
        }
        content.record { this@drawWithContent.drawContent() }
        drawLayer(content)
        // The sharp list fades in below the edge; with blur it gives way to a blurred copy.
        drawRect(
            Brush.verticalGradient(
                (if (canBlur) 0.35f else 0f) to Color.Transparent,
                1f to Color.Black,
                startY = 0f,
                endY = edge,
            ),
            blendMode = BlendMode.DstIn,
        )
        if (canBlur) {
            val radius = blur.toPx() * amount
            blurred.compositingStrategy = LayerCompositing.Offscreen
            blurred.clip = true
            blurred.renderEffect = BlurEffect(radius, radius, TileMode.Decal)
            blurred.record(IntSize(ceil(size.width).toInt(), ceil(edge).toInt())) {
                drawLayer(content)
                drawRect(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.45f to Color.Black,
                        1f to Color.Transparent,
                        startY = 0f,
                        endY = edge,
                    ),
                    blendMode = BlendMode.DstIn,
                )
            }
            drawLayer(blurred)
        }
    }
}
