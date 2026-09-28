package com.limcore.vpn.ui

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Softens the edges of a scrolling list: what passes under them blurs more and more
 * (Android 13+) and fades out instead of being cut off sharply. [top] and [bottom]
 * (0…1) bring each edge in, e.g. only while the list can scroll that way.
 */
@Composable
fun Modifier.softEdges(top: Float, bottom: Float, height: Dp = 56.dp, blur: Dp = 12.dp): Modifier {
    val content = rememberGraphicsLayer()
    val topBand = rememberGraphicsLayer()
    val bottomBand = rememberGraphicsLayer()
    val progressive = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) runCatching { ProgressiveBlur()::effect }.getOrNull() else null
    }
    return graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen).drawWithContent {
        // Whole pixels: a fractional border would leave a row half covered by both the
        // sharp list and the band, showing a thin line of background between them.
        val topEdge = (height.toPx() * top).roundToInt().toFloat()
        val bottomEdge = (height.toPx() * bottom).roundToInt().toFloat()
        if (topEdge < 1f && bottomEdge < 1f) {
            drawContent()
            return@drawWithContent
        }
        content.record { this@drawWithContent.drawContent() }
        if (progressive == null) {
            drawLayer(content)
        } else {
            val width = ceil(size.width).toInt()
            val radius = blur.toPx()
            // Bands are a bit taller than the edge so the blur near it samples real content.
            val pad = ceil(radius).toInt()
            clipRect(top = topEdge, bottom = size.height - bottomEdge) { drawLayer(content) }
            if (topEdge >= 1f) {
                topBand.clip = true
                topBand.renderEffect = progressive(topEdge, topEdge, radius * top)
                topBand.record(IntSize(width, ceil(topEdge).toInt() + pad)) { drawLayer(content) }
                clipRect(bottom = topEdge) { drawLayer(topBand) }
            }
            if (bottomEdge >= 1f) {
                val bandTop = size.height - bottomEdge - pad
                bottomBand.clip = true
                bottomBand.renderEffect = progressive(pad.toFloat(), -bottomEdge, radius * bottom)
                bottomBand.record(IntSize(width, ceil(bottomEdge).toInt() + pad)) {
                    translate(top = -bandTop) { drawLayer(content) }
                }
                clipRect(top = size.height - bottomEdge) {
                    translate(top = bandTop) { drawLayer(bottomBand) }
                }
            }
        }
        // Fade out towards the very edges; the blur takes the rest of the band.
        val fade = if (progressive == null) 1f else 0.8f
        drawRect(
            Brush.verticalGradient(
                0f to Color.Transparent,
                (topEdge * fade / size.height).coerceIn(0f, 0.5f) to Color.Black,
                (1 - bottomEdge * fade / size.height).coerceIn(0.5f, 1f) to Color.Black,
                1f to Color.Transparent,
            ),
            blendMode = BlendMode.DstIn,
        )
    }
}

/**
 * A blur whose radius grows from nothing at `edgeY` to `radius` a `span` away from it
 * (negative: downwards), done as two one-dimensional passes of an AGSL shader.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class ProgressiveBlur {
    private val horizontal = RuntimeShader(SHADER).apply { setFloatUniform("direction", 1f, 0f) }
    private val vertical = RuntimeShader(SHADER).apply { setFloatUniform("direction", 0f, 1f) }

    fun effect(edgeY: Float, span: Float, radius: Float): androidx.compose.ui.graphics.RenderEffect {
        for (shader in listOf(horizontal, vertical)) {
            shader.setFloatUniform("edgeY", edgeY)
            shader.setFloatUniform("span", span)
            shader.setFloatUniform("maxRadius", radius)
        }
        return RenderEffect.createChainEffect(
            RenderEffect.createRuntimeShaderEffect(vertical, "content"),
            RenderEffect.createRuntimeShaderEffect(horizontal, "content"),
        ).asComposeRenderEffect()
    }

    private companion object {
        const val SHADER = """
uniform shader content;
uniform float edgeY;
uniform float span;
uniform float maxRadius;
uniform float2 direction;

half4 main(float2 p) {
    float t = clamp((edgeY - p.y) / span, 0.0, 1.0);
    float r = maxRadius * t * t * (3.0 - 2.0 * t);
    if (r < 0.5) return content.eval(p);
    half4 sum = half4(0.0);
    float total = 0.0;
    for (int i = -16; i <= 16; i++) {
        float k = float(i) / 16.0;
        float w = exp(-2.0 * k * k);
        sum += content.eval(p + direction * (k * r)) * half(w);
        total += w;
    }
    return sum / half(total);
}
"""
    }
}
