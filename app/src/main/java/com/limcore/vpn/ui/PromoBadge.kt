package com.limcore.vpn.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.limcore.vpn.R
import com.limcore.vpn.ui.theme.LocalGradients
import java.net.URI

/**
 * Where a promoted link leads, told by its host; picks the badge and the default title.
 * [badge] is the service's logo in its own colors, [mark] the white logo alone for a background
 * from promo.json (res/drawable/promo_*, from the official logos).
 */
enum class PromoKind(val title: Int, @param:DrawableRes val badge: Int?, @param:DrawableRes val mark: Int?) {
    TELEGRAM(R.string.promo_telegram, R.drawable.promo_telegram, R.drawable.promo_telegram_mark),
    INSTAGRAM(R.string.promo_instagram, R.drawable.promo_instagram, R.drawable.promo_instagram_mark),
    WHATSAPP(R.string.promo_whatsapp, R.drawable.promo_whatsapp, R.drawable.promo_whatsapp_mark),
    VK(R.string.promo_vk, R.drawable.promo_vk, R.drawable.promo_vk_mark),
    YOUTUBE(R.string.promo_youtube, R.drawable.promo_youtube, R.drawable.promo_youtube_mark),
    WEBSITE(R.string.promo_website, null, null),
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
 * The service's round logo; a globe in the accent for other sites. [fill] replaces the
 * service's colors under its white mark.
 */
@Composable
fun PromoBadge(kind: PromoKind, size: Dp = 40.dp, fill: Brush? = null) {
    if (kind.badge != null && fill == null) {
        Image(painterResource(kind.badge), null, Modifier.size(size))
        return
    }
    val primary = MaterialTheme.colorScheme.primary
    val background = fill ?: LocalGradients.current.accent ?: Brush.verticalGradient(listOf(primary, primary))
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(background),
        contentAlignment = Alignment.Center,
    ) {
        if (kind.mark != null) {
            Image(painterResource(kind.mark), null, Modifier.fillMaxSize())
        } else {
            val ink = if (fill == null) MaterialTheme.colorScheme.onPrimary else Color.White
            Icon(LucideIcons.Globe, null, Modifier.size(size * 0.58f), tint = ink)
        }
    }
}
