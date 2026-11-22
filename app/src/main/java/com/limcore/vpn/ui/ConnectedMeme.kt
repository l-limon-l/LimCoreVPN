package com.limcore.vpn.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.limcore.vpn.R
import kotlinx.coroutines.isActive

/** 30 transparent 100 px frames (0.5 s at 60 fps: the 13-frame 25 fps clip with motion-interpolated
 * frames between) in a 6 × 5 sheet. A sprite sheet also works on Android 8, without an
 * animated-image decoder. The frame follows the clock, so it keeps pace on 90 and 120 Hz screens.
 */
@Composable
fun ConnectedMeme(modifier: Modifier = Modifier, contentDescription: String) {
    val sprite = ImageBitmap.imageResource(R.drawable.meme_connected)
    val tint = memeColorFilter()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var frame by remember { mutableIntStateOf(0) }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val start = withFrameMillis { it }
            while (isActive) {
                withFrameMillis { now -> frame = ((now - start) * FRAMES / PERIOD_MS % FRAMES).toInt() }
            }
        }
    }
    Canvas(modifier.semantics { this.contentDescription = contentDescription }) {
        drawImage(
            sprite,
            srcOffset = IntOffset(frame % COLUMNS * CELL, frame / COLUMNS * CELL),
            srcSize = IntSize(CELL, CELL),
            dstSize = IntSize(size.width.toInt(), size.height.toInt()),
            colorFilter = tint,
            filterQuality = FilterQuality.Medium,
        )
    }
}

private const val FRAMES = 30
private const val COLUMNS = 6
private const val CELL = 100
private const val PERIOD_MS = 500L
