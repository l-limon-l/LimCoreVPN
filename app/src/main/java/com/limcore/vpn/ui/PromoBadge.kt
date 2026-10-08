package com.limcore.vpn.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limcore.vpn.R
import com.limcore.vpn.ui.theme.LocalGradients
import java.net.URI

/** Where a promoted link leads, told by its host; picks the badge and the default title. */
enum class PromoKind(val title: Int) {
    TELEGRAM(R.string.promo_telegram),
    INSTAGRAM(R.string.promo_instagram),
    WHATSAPP(R.string.promo_whatsapp),
    VK(R.string.promo_vk),
    YOUTUBE(R.string.promo_youtube),
    WEBSITE(R.string.promo_website),
    ;

    companion object {
        /** A built-in mark named in promo.json ([com.limcore.vpn.data.PromoMark]). */
        fun named(name: String): PromoKind? = when (name) {
            "telegram" -> TELEGRAM
            "instagram" -> INSTAGRAM
            "whatsapp" -> WHATSAPP
            "vk" -> VK
            "youtube" -> YOUTUBE
            "globe" -> WEBSITE
            else -> null
        }

        fun of(url: String): PromoKind {
            val host = runCatching { URI(url).host }.getOrNull()?.lowercase()?.removePrefix("www.").orEmpty()
            fun on(vararg domains: String) = domains.any { host == it || host.endsWith(".$it") }
            return when {
                on("t.me", "telegram.me", "telegram.org", "telegram.dog") -> TELEGRAM
                on("instagram.com", "instagr.am") -> INSTAGRAM
                on("wa.me", "whatsapp.com") -> WHATSAPP
                on("vk.com", "vk.ru", "vk.me") -> VK
                on("youtube.com", "youtu.be") -> YOUTUBE
                else -> WEBSITE
            }
        }
    }
}

/**
 * A round badge in the service's own colors with its white mark; a globe for other sites.
 * [fill] replaces the service's colors.
 */
@Composable
fun PromoBadge(kind: PromoKind, size: Dp = 40.dp, fill: Brush? = null) {
    val accent = LocalGradients.current.accent
    val primary = MaterialTheme.colorScheme.primary
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    val background = fill ?: when (kind) {
        PromoKind.TELEGRAM -> Brush.verticalGradient(listOf(Color(0xFF2AABEE), Color(0xFF229ED9)))
        PromoKind.INSTAGRAM -> Brush.linearGradient(
            listOf(Color(0xFFFEDA77), Color(0xFFF58529), Color(0xFFDD2A7B), Color(0xFF8134AF), Color(0xFF515BD4)),
            start = Offset(0f, Float.POSITIVE_INFINITY),
            end = Offset(Float.POSITIVE_INFINITY, 0f),
        )
        PromoKind.WHATSAPP -> Brush.verticalGradient(listOf(Color(0xFF5FFC7B), Color(0xFF28D146)))
        PromoKind.VK -> Brush.verticalGradient(listOf(Color(0xFF0077FF), Color(0xFF0077FF)))
        PromoKind.YOUTUBE -> Brush.verticalGradient(listOf(Color(0xFFFF0033), Color(0xFFE00000)))
        PromoKind.WEBSITE -> accent ?: Brush.verticalGradient(listOf(primary, primary))
    }
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(background),
        contentAlignment = Alignment.Center,
    ) {
        if (kind == PromoKind.VK) {
            Text("VK", color = Color.White, fontWeight = FontWeight.Black, fontSize = (size.value * 0.36f).sp, letterSpacing = 0.sp)
        } else {
            val mark = if (kind == PromoKind.WEBSITE && fill == null) onPrimary else Color.White
            Canvas(Modifier.fillMaxSize()) {
                // Marks are drawn in a 24×24 box, like the icons.
                withTransform({ scale(this.size.width / 24f, this.size.height / 24f, pivot = Offset.Zero) }) {
                    when (kind) {
                        PromoKind.TELEGRAM -> drawPath(TELEGRAM_PLANE, mark)
                        PromoKind.INSTAGRAM -> instagram(mark)
                        PromoKind.WHATSAPP -> whatsapp(mark)
                        PromoKind.YOUTUBE -> youtube(mark)
                        else -> inset(5f) { GLOBE.forEach { drawPath(it, mark, style = LINE) } }
                    }
                }
            }
        }
    }
}

private val LINE = Stroke(width = 2f, cap = StrokeCap.Round, join = StrokeJoin.Round)

private fun path(d: String): Path = PathParser().parsePathString(d).toPath()

/** Telegram's paper plane, placed in the circle as in its logo. */
private val TELEGRAM_PLANE = path(
    "M16.906 7.224c.1-.002.321.023.465.14a.506.506 0 0 1 .171.325c.016.093.036.306.02.472" +
        "-.18 1.898-.962 6.502-1.36 8.627-.168.9-.499 1.201-.82 1.23-.696.065-1.225-.46-1.9-.902" +
        "-1.056-.693-1.653-1.124-2.678-1.8-1.185-.78-.417-1.21.258-1.91.177-.184 3.247-2.977 3.307-3.23" +
        ".007-.032.014-.15-.056-.212s-.174-.041-.249-.024c-.106.024-1.793 1.14-5.061 3.345" +
        "-.48.33-.913.49-1.302.48-.428-.008-1.252-.241-1.865-.44-.752-.245-1.349-.374-1.297-.789" +
        ".027-.216.325-.437.893-.663 3.498-1.524 5.83-2.529 6.998-3.014 3.332-1.386 4.025-1.627 4.476-1.635z",
)

private val CHAT_BUBBLE = path("M7.9 20A9 9 0 1 0 4 16.1L2 22Z")
private val PHONE = path(
    "M22 16.92v3a2 2 0 0 1-2.18 2 19.79 19.79 0 0 1-8.63-3.07 19.5 19.5 0 0 1-6-6 19.79 19.79 0 0 1" +
        "-3.07-8.67A2 2 0 0 1 4.11 2h3a2 2 0 0 1 2 1.72 12.84 12.84 0 0 0 .7 2.81 2 2 0 0 1-.45 2.11" +
        "L8.09 9.91a16 16 0 0 0 6 6l1.27-1.27a2 2 0 0 1 2.11-.45 12.84 12.84 0 0 0 2.81.7A2 2 0 0 1 22 16.92z",
)
private val GLOBE = listOf(
    path("M22 12a10 10 0 1 1-20 0 10 10 0 0 1 20 0z"),
    path("M12 2a14.5 14.5 0 0 0 0 20 14.5 14.5 0 0 0 0-20"),
    path("M2 12h20"),
)

/** Draws [block] (a 24×24 mark) shrunk into the box minus [margin] on each side. */
private fun DrawScope.inset(margin: Float, block: DrawScope.() -> Unit) {
    val k = (24f - 2 * margin) / 24f
    withTransform({
        translate(margin, margin)
        scale(k, k, pivot = Offset.Zero)
    }, block)
}

/** Camera outline: rounded square, lens and flash dot. */
private fun DrawScope.instagram(color: Color) {
    val line = Stroke(width = 1.8f)
    drawRoundRect(color, Offset(6f, 6f), Size(12f, 12f), CornerRadius(3.6f), style = line)
    drawCircle(color, 2.9f, Offset(12f, 12f), style = line)
    drawCircle(color, 0.85f, Offset(15.4f, 8.6f))
}

/** Speech bubble with a handset inside. */
private fun DrawScope.whatsapp(color: Color) {
    inset(4.5f) {
        drawPath(CHAT_BUBBLE, color, style = LINE)
        inset(6.6f) { drawPath(PHONE, color) }
    }
}

/** The play button: a white rounded rectangle would hide the red, so just the triangle, large. */
private fun DrawScope.youtube(color: Color) {
    val triangle = Path().apply {
        moveTo(9.6f, 7.8f)
        lineTo(17f, 12f)
        lineTo(9.6f, 16.2f)
        close()
    }
    drawPath(triangle, color)
    drawPath(triangle, color, style = Stroke(width = 1.4f, join = StrokeJoin.Round))
}
