package com.limcore.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.loadSvgPainter
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Country flags as round badges, the way Happ shows servers. Windows fonts can't draw flag
 * emoji, so the flags are SVGs from flag-icons (MIT, resources/flags) picked by the
 * regional-indicator letters of the emoji at the start of a server name.
 */
object Flags {
    private val cache = HashMap<String, Painter?>()

    fun painter(code: String, density: Density): Painter? = synchronized(cache) {
        cache.getOrPut(code) {
            Flags::class.java.getResourceAsStream("/flags/$code.svg")?.use { runCatching { loadSvgPainter(it, density) }.getOrNull() }
        }
    }
}

/** The flag of [flag] (an emoji such as 🇫🇮), or a globe when the name has none. */
@Composable
fun FlagBadge(flag: String?, size: Dp = 22.dp) {
    val code = flagCode(flag)?.lowercase()
    val painter = code?.let { Flags.painter(it, LocalDensity.current) }
    if (painter != null) {
        Image(
            painter,
            contentDescription = code,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .border(0.5.dp, Color.Black.copy(alpha = 0.25f), CircleShape),
        )
    } else {
        Box(
            Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            Icon(LucideIcons.Globe, null, Modifier.size(size * 0.62f), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
