package com.limcore.vpn.ui

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Softens the edges of a scrolling list: what passes under them blurs more and more
 * (Android 13+) and fades out instead of being cut off sharply. Each edge grows with how
 * far the list can still scroll that way, so it's gone exactly when the list reaches its
 * end, even after a fast fling.
 */
@Composable
fun Modifier.softEdges(list: LazyListState, height: Dp = 56.dp, blur: Dp = 12.dp): Modifier {
    val content = rememberGraphicsLayer()
    val progressive = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) runCatching { ProgressiveBlur()::effect }.getOrNull() else null
    }
    return graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen).drawWithContent {
        // Read while drawing, so scrolling redraws without recomposing.
        val band = height.toPx()
        val top = (list.scrolledFromStart() / band).coerceIn(0f, 1f)
        val bottom = (list.leftToEnd() / band).coerceIn(0f, 1f)
        val topEdge = band * top
        val bottomEdge = band * bottom
        if (topEdge < 1f && bottomEdge < 1f) {
            drawContent()
            return@drawWithContent
        }
        content.record { this@drawWithContent.drawContent() }
        // One pass over the whole list, with no blur in the middle: nothing is stitched
        // together, so there is no seam where the blur ends.
        val radius = blur.toPx()
        content.renderEffect = progressive?.invoke(topEdge, bottomEdge, size.height, radius * top, radius * bottom)
        drawLayer(content)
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

/** Pixels the list is scrolled from its start (at least a band's worth past the first item). */
private fun LazyListState.scrolledFromStart(): Float =
    if (firstVisibleItemIndex > 0) Float.MAX_VALUE else firstVisibleItemScrollOffset.toFloat()

/** Pixels the list can still scroll towards its end. */
private fun LazyListState.leftToEnd(): Float {
    val info = layoutInfo
    val last = info.visibleItemsInfo.lastOrNull() ?: return 0f
    if (last.index < info.totalItemsCount - 1) return Float.MAX_VALUE
    return (last.offset + last.size + info.afterContentPadding - info.viewportEndOffset).toFloat().coerceAtLeast(0f)
}

/**
 * A blur whose radius grows from nothing, a band's height away from the top and bottom
 * of the layer, to the band's radius at the layer's edge; done as two one-dimensional
 * passes of an AGSL shader.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class ProgressiveBlur {
    private val horizontal = RuntimeShader(SHADER).apply { setFloatUniform("direction", 1f, 0f) }
    private val vertical = RuntimeShader(SHADER).apply { setFloatUniform("direction", 0f, 1f) }

    fun effect(
        topEdge: Float,
        bottomEdge: Float,
        layerHeight: Float,
        topRadius: Float,
        bottomRadius: Float,
    ): androidx.compose.ui.graphics.RenderEffect {
        for (shader in listOf(horizontal, vertical)) {
            shader.setFloatUniform("topEdge", topEdge)
            shader.setFloatUniform("bottomEdge", bottomEdge)
            shader.setFloatUniform("layerHeight", layerHeight)
            shader.setFloatUniform("topRadius", topRadius)
            shader.setFloatUniform("bottomRadius", bottomRadius)
        }
        return RenderEffect.createChainEffect(
            RenderEffect.createRuntimeShaderEffect(vertical, "content"),
            RenderEffect.createRuntimeShaderEffect(horizontal, "content"),
        ).asComposeRenderEffect()
    }

    private companion object {
        const val SHADER = """
uniform shader content;
uniform float topEdge;
uniform float bottomEdge;
uniform float layerHeight;
uniform float topRadius;
uniform float bottomRadius;
uniform float2 direction;

float ramp(float x) {
    x = clamp(x, 0.0, 1.0);
    return x * x * (3.0 - 2.0 * x);
}

half4 main(float2 p) {
    float r = 0.0;
    if (topEdge > 0.0) r = max(r, topRadius * ramp((topEdge - p.y) / topEdge));
    if (bottomEdge > 0.0) r = max(r, bottomRadius * ramp((p.y - layerHeight + bottomEdge) / bottomEdge));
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
