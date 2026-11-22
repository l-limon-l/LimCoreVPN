package com.limcore.vpn.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.limcore.vpn.app
import com.limcore.vpn.data.MemeFaceColor

/** The meme emoji's colour from Settings → Meme settings: null draws them as they are. */
@Composable
fun memeColorFilter(): ColorFilter? {
    val settings = LocalContext.current.app.settings
    val mode by settings.memeFaceColor.state.collectAsStateWithLifecycle()
    val custom by settings.memeFaceCustom.state.collectAsStateWithLifecycle()
    val target = when (mode) {
        MemeFaceColor.ORIGINAL -> return null
        MemeFaceColor.THEME -> MaterialTheme.colorScheme.primary
        MemeFaceColor.CUSTOM -> Color(custom)
    }
    return remember(target) { memeTint(target) }
}

/**
 * Tones a picture in one colour, as Material's tonal palettes do: each pixel keeps its
 * lightness relative to the emoji's yellow face, so the face takes [target] itself, the hand
 * and shading come out as darker tones of it and black stays black. Alpha is untouched.
 */
fun memeTint(target: Color): ColorFilter {
    // Rec. 709 luminance weights; the face yellow (#FFCC4D) has a luminance of about 0.81.
    val wr = 0.2126f / FACE_LUMINANCE
    val wg = 0.7152f / FACE_LUMINANCE
    val wb = 0.0722f / FACE_LUMINANCE
    val (r, g, b) = Triple(target.red, target.green, target.blue)
    return ColorFilter.colorMatrix(
        ColorMatrix(
            floatArrayOf(
                r * wr, r * wg, r * wb, 0f, 0f,
                g * wr, g * wg, g * wb, 0f, 0f,
                b * wr, b * wg, b * wb, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            ),
        ),
    )
}

private const val FACE_LUMINANCE = 0.81f
