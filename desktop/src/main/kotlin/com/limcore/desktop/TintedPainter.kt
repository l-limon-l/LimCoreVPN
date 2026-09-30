package com.limcore.desktop

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter

/** [painter] drawn in [color] (Lucide vectors are black strokes; the tray has no content color). */
class TintedPainter(private val painter: Painter, private val color: Color) : Painter() {
    override val intrinsicSize: Size get() = painter.intrinsicSize

    override fun DrawScope.onDraw() {
        with(painter) { draw(size, colorFilter = ColorFilter.tint(color)) }
    }
}
