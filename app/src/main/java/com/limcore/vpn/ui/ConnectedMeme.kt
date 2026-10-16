package com.limcore.vpn.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** Original clip: 13 transparent 100px frames at 25 fps, stored in a 5 × 3 sheet.
 * A sprite sheet also works on Android 8, without an animated-image decoder.
 */
@Composable
fun ConnectedMeme(modifier: Modifier = Modifier, contentDescription: String) {
    val sprite = ImageBitmap.imageResource(R.drawable.meme_connected)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var frame by remember { mutableIntStateOf(0) }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            frame = 0
            while (isActive) {
                delay(40)
                frame = (frame + 1) % 13
            }
        }
    }
    Canvas(modifier.semantics { this.contentDescription = contentDescription }) {
        drawImage(
            sprite,
            srcOffset = IntOffset(frame % 5 * 100, frame / 5 * 100),
            srcSize = IntSize(100, 100),
            dstSize = IntSize(size.width.toInt(), size.height.toInt()),
            filterQuality = FilterQuality.Medium,
        )
    }
}
