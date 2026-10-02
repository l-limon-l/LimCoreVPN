package com.limcore.vpn.ui

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Country flags as rounded squares, the way Happ shows servers, instead of the system's emoji
 * font. Square flags from flag-icons (MIT), pre-rendered to assets/flags/<code>.webp.
 */
object Flags {
    private val cache = HashMap<String, ImageBitmap?>()

    fun bitmap(context: Context, code: String): ImageBitmap? = synchronized(cache) {
        cache.getOrPut(code) {
            runCatching {
                context.assets.open("flags/$code.webp").use { BitmapFactory.decodeStream(it)?.asImageBitmap() }
            }.getOrNull()
        }
    }
}

/** "fi" for 🇫🇮: the two regional-indicator letters of a flag emoji, or null. */
fun flagCode(flag: String?): String? {
    if (flag == null) return null
    val letters = flag.codePoints().toArray().filter { it in 0x1F1E6..0x1F1FF }
    if (letters.size != 2) return null
    return letters.joinToString("") { ('a' + (it - 0x1F1E6)).toString() }
}

/** The flag of [flag] (an emoji such as 🇫🇮), or [fallback] (a globe by default) when there is none. */
@Composable
fun FlagBadge(flag: String?, size: Dp = 28.dp, fallback: ImageVector = LucideIcons.Globe) {
    val shape = RoundedCornerShape(size * 0.22f)
    val code = flagCode(flag)
    val context = LocalContext.current
    // 96px WebPs decode in well under a millisecond, and only once per country.
    val bitmap = remember(code) { code?.let { Flags.bitmap(context, it) } }
    if (bitmap != null) {
        Image(
            bitmap,
            contentDescription = code,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(size)
                .clip(shape)
                .border(0.5.dp, Color.Black.copy(alpha = 0.25f), shape),
        )
    } else {
        Box(
            Modifier.size(size).clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            Icon(fallback, null, Modifier.size(size * 0.62f), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
