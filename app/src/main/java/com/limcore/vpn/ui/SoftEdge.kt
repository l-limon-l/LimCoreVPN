package com.limcore.vpn.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Fade the edges without recording and blurring the whole list on every scroll frame. */
fun Modifier.softEdges(list: LazyListState, height: Dp = 56.dp): Modifier =
    pointerInput(list, height) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                for (change in event.changes) {
                    if (!change.changedToDownIgnoreConsumed()) continue
                    val edges = list.fadeEdges(height.toPx(), size.height.toFloat())
                    // Clickables require an unconsumed down. LazyColumn can still take
                    // the drag because movement events are left untouched.
                    if (edges.blocks(change.position.y, size.height.toFloat())) change.consume()
                }
            }
        }
    }.graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen).drawWithContent {
        drawContent()
        val (topEdge, bottomEdge) = list.fadeEdges(height.toPx(), size.height)
        if (topEdge < 1f && bottomEdge < 1f) return@drawWithContent
        drawRect(
            Brush.verticalGradient(
                0f to Color.Transparent,
                (topEdge / size.height).coerceIn(0f, 0.5f) to Color.Black,
                (1 - bottomEdge / size.height).coerceIn(0.5f, 1f) to Color.Black,
                1f to Color.Transparent,
            ),
            blendMode = BlendMode.DstIn,
        )
    }

internal data class FadeEdges(val top: Float, val bottom: Float) {
    fun blocks(y: Float, height: Float) = (top >= 1f && y < top) || (bottom >= 1f && y >= height - bottom)
}

private fun LazyListState.fadeEdges(band: Float, height: Float): FadeEdges {
    val limit = minOf(band, height / 2)
    return FadeEdges(minOf(scrolledFromStart(), limit), minOf(leftToEnd(), limit))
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
