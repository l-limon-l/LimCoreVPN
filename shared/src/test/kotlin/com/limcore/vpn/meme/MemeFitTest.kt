package com.limcore.vpn.meme

import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import org.junit.Test

/**
 * Fits [ThinkingMeme.Params] to the original GIF's frames: LIMCORE_MEME_FIT=<folder with
 * think_01.png … think_30.png (192 px cells)>. Compares face, features and hand pixel by pixel
 * and prints the best parameters; writes fit.png (original above, model below).
 */
class MemeFitTest {
    private val size = 64

    @Test fun `fit the thinking emoji to the original`() {
        val folder = System.getenv("LIMCORE_MEME_FIT") ?: return
        val originals = (1..30).map { labels(ImageIO.read(File(folder, "think_%02d.png".format(it)))) }

        fun score(p: ThinkingMeme.Params, every: Int = 1): Double {
            var total = 0.0
            var n = 0
            for (k in originals.indices step every) {
                total += match(originals[k], render(ThinkingMeme.frame(k / 30f, p)))
                n++
            }
            return total / n
        }

        var best = ThinkingMeme.Params()
        var bestScore = -1.0
        fun consider(p: ThinkingMeme.Params, every: Int = 1) {
            val s = score(p, every)
            if (s > bestScore) {
                bestScore = s
                best = p
            }
        }
        // Coarse: turn and phase.
        for (turn in listOf(120)) for (phase in -30..30 step 5) for (radius in listOf(1.0f, 1.15f, 1.3f, 1.45f)) {
            consider(ThinkingMeme.Params(turn = turn.toFloat(), phase = phase.toFloat(), handRadius = radius), every = 2)
        }
        println("coarse $best $bestScore")
        bestScore = score(best)
        repeat(1) { round ->
            val b = best
            for (scale in 85..125 step 2) for (dx in -8..8) for (dy in -8..8) {
                consider(b.copy(scale = scale / 100f, dx = dx * 0.5f, dy = dy * 0.5f), every = 3)
            }
            bestScore = score(best)
            val c = best
            for (phase in -6..6) consider(c.copy(phase = c.phase + phase))
            val d = best
            for (radius in 90..170 step 3) for (thickness in 0..36 step 3) {
                consider(d.copy(handRadius = radius / 100f, handThickness = thickness / 100f))
            }
            println("round $round $best $bestScore")
        }
        val sheet = BufferedImage(30 * 96, 2 * 96, BufferedImage.TYPE_INT_RGB)
        val g = sheet.createGraphics()
        for (k in 0 until 30) {
            g.drawImage(ImageIO.read(File(folder, "think_%02d.png".format(k + 1))), k * 96, 0, 96, 96, null)
            g.drawImage(picture(ThinkingMeme.frame(k / 30f, best), 96), k * 96, 96, null)
        }
        g.dispose()
        ImageIO.write(sheet, "png", File(folder, "fit.png"))
        println("BEST $best score=$bestScore")
    }

    /** 0 background, 1 face, 2 features, 3 hand, at [size] px. */
    private fun labels(image: BufferedImage): IntArray {
        val step = image.width / size
        val palette = listOf(0xFFCB4C to 1, 0x65471B to 2, 0xF19020 to 3)
        return IntArray(size * size) { i ->
            val argb = image.getRGB((i % size) * step + step / 2, (i / size) * step + step / 2)
            if ((argb ushr 24) < 128) return@IntArray 0
            palette.minBy { (rgb, _) -> distance(rgb, argb) }.second
        }
    }

    private fun distance(a: Int, b: Int): Int {
        fun d(shift: Int) = ((a shr shift) and 0xFF) - ((b shr shift) and 0xFF)
        return d(16) * d(16) + d(8) * d(8) + d(0) * d(0)
    }

    private fun render(frame: MemeFrame): IntArray {
        val image = BufferedImage(size, size, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF)
        val scale = size / frame.box.toDouble()
        g.scale(scale, scale)
        frame.shapes.forEach { shape ->
            g.color = Color(
                when (shape.role) {
                    MemeRole.FACE -> 1
                    MemeRole.DETAILS -> 2
                    else -> 3
                },
                0,
                0,
            )
            g.fill(path(shape))
        }
        g.dispose()
        return IntArray(size * size) { (image.getRGB(it % size, it / size) shr 16) and 0xFF }
    }

    private fun picture(frame: MemeFrame, px: Int): BufferedImage {
        val image = BufferedImage(px, px, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        val scale = px / frame.box.toDouble()
        g.scale(scale, scale)
        frame.shapes.forEach { shape ->
            g.color = Color(memeTone(MemeColors.ORIGINAL[shape.role], shape.tone))
            g.fill(path(shape))
        }
        g.dispose()
        return image
    }

    private fun path(shape: MemeShape) = Path2D.Float().apply {
        shape.contours.forEach { c ->
            moveTo(c[0], c[1])
            for (i in 2 until c.size step 2) lineTo(c[i], c[i + 1])
            closePath()
        }
    }

    /** Agreement on the union of both pictures, features weighted up (they're small). */
    private fun match(a: IntArray, b: IntArray): Double {
        var agree = 0.0
        var union = 0.0
        for (i in a.indices) {
            if (a[i] == 0 && b[i] == 0) continue
            val weight = if (a[i] == 2 || b[i] == 2) 3.0 else 1.0
            union += weight
            if (a[i] == b[i]) agree += weight
        }
        return agree / union
    }
}
