package com.limcore.vpn.meme

import java.awt.BasicStroke
import java.awt.Color
import java.awt.MultipleGradientPaint
import java.awt.RadialGradientPaint
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.geom.Point2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MemeSceneTest {
    @Test fun `svg paths flatten into closed contours`() {
        val box = SvgPath.parse("M0 0h10v10H0z")
        assertEquals(1, box.size)
        assertEquals(listOf(0f, 0f, 10f, 0f, 10f, 10f, 0f, 10f), box[0].toList())
        // A relative moveto after z starts from the closed contour's start; implicit commands repeat.
        val two = SvgPath.parse("M1 1l2 0 0 2zm5 0l1 1")
        assertEquals(2, two.size)
        assertEquals(listOf(6f, 1f, 7f, 2f), two[1].toList())
    }

    @Test fun `cubic segments end exactly on their end points`() {
        val c = SvgPath.parse("M0 0C0 10 10 10 10 0s10-10 10 0", segments = 8)[0]
        assertEquals(10f, c[16], 1e-4f)
        assertEquals(0f, c[17], 1e-4f)
        assertEquals(20f, c[c.size - 2], 1e-4f)
    }

    @Test fun `the thinking loop is seamless`() {
        val first = ThinkingMeme.frame(0f).shapes
        val last = ThinkingMeme.frame(0.99999f).shapes
        assertEquals(first.size, last.size)
        val a = first.flatMap { s -> s.contours.flatMap { it.toList() } }.sorted()
        val b = last.flatMap { s -> s.contours.flatMap { it.toList() } }.sorted()
        assertEquals(a.size, b.size)
        a.indices.forEach { assertEquals(a[it], b[it], 0.01f) }
    }

    @Test fun `every frame stays inside its box`() {
        for (k in 0 until 60) {
            for (frame in listOf(ThinkingMeme.frame(k / 60f), CoolMeme.frame(k / 60f))) {
                frame.shapes.forEach { shape ->
                    shape.contours.forEach { c ->
                        // The hand and glove may reach a little past the box, as in the originals.
                        val margin = frame.box * 0.08f
                        c.forEach { assertTrue("$it outside ${frame.box}", it >= -margin && it <= frame.box + margin) }
                    }
                }
            }
        }
    }

    @Test fun `tones mix towards black and white`() {
        assertEquals(0xFF7F7F7F.toInt(), memeTone(0xFFFFFFFF.toInt(), -0.5f))
        assertEquals(0xFF000000.toInt(), memeTone(0xFF123456.toInt(), -1f))
        assertEquals(0x80FFFFFF.toInt(), memeTone(0x80123456.toInt(), 1f))
    }

    /** LIMCORE_MEME_SHEETS=<folder>: contact sheets of both loops for checking them by eye. */
    @Test fun `render contact sheets`() {
        val folder = System.getenv("LIMCORE_MEME_SHEETS") ?: return
        File(folder).mkdirs()
        sheet(File(folder, "think.png"), 72, 12) { ThinkingMeme.frame(it) }
        sheet(File(folder, "cool13.png"), 13, 13) { CoolMeme.frame(it) }
        sheet(File(folder, "cool.png"), 30, 6) { CoolMeme.frame(it) }
        val blue = MemeColors(0xFF64B5F6.toInt(), 0xFF0D2A45.toInt(), 0xFF1E88E5.toInt(), 0xFF0D2A45.toInt(), 0xFFE3F2FD.toInt())
        sheet(File(folder, "think-blue.png"), 12, 6, blue) { ThinkingMeme.frame(it) }
        sheet(File(folder, "cool-blue.png"), 6, 6, blue) { CoolMeme.frame(it) }
    }

    private fun sheet(file: File, frames: Int, columns: Int, colors: MemeColors = MemeColors.ORIGINAL, frame: (Float) -> MemeFrame) {
        val cell = 192
        val rows = (frames + columns - 1) / columns
        val image = BufferedImage(columns * cell, rows * cell, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        g.color = Color(0x30, 0x30, 0x30)
        g.fillRect(0, 0, image.width, image.height)
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        for (k in 0 until frames) {
            val f = frame(k / frames.toFloat())
            val scale = cell / f.box
            val saved = g.transform
            g.translate((k % columns) * cell.toDouble(), (k / columns) * cell.toDouble())
            g.scale(scale.toDouble(), scale.toDouble())
            f.shapes.forEach { shape ->
                val path = Path2D.Float(if (shape is MemeFill && shape.evenOdd) Path2D.WIND_EVEN_ODD else Path2D.WIND_NON_ZERO)
                shape.contours.forEach { c ->
                    path.moveTo(c[0], c[1])
                    for (i in 2 until c.size step 2) path.lineTo(c[i], c[i + 1])
                    if (shape is MemeFill) path.closePath()
                }
                val argb = memeTone(colors[shape.role], shape.tone)
                val color = Color(argb and 0xFFFFFF or ((((argb ushr 24) * shape.alpha).toInt()) shl 24), true)
                when (shape) {
                    is MemeFill -> {
                        val gradient = shape.gradient
                        g.paint = if (gradient == null) {
                            color
                        } else {
                            val edge = memeTone(colors[shape.role], gradient.edgeTone)
                            RadialGradientPaint(
                                Point2D.Float(gradient.cx, gradient.cy), gradient.radius, floatArrayOf(0f, 1f),
                                arrayOf(color, Color(edge, true)), MultipleGradientPaint.CycleMethod.NO_CYCLE,
                            )
                        }
                        g.fill(path)
                    }
                    is MemeStroke -> {
                        g.paint = color
                        g.stroke = BasicStroke(shape.width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                        g.draw(path)
                    }
                }
            }
            g.transform = saved
        }
        g.dispose()
        ImageIO.write(image, "png", file)
    }
}
