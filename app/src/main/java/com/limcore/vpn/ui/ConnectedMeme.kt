package com.limcore.vpn.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.limcore.vpn.meme.CoolMeme
import com.limcore.vpn.meme.memePhase
import kotlinx.coroutines.isActive

/** 😎 rocking to the beat, drawn as vectors every display frame (meme/CoolMeme). */
@Composable
fun ConnectedMeme(modifier: Modifier = Modifier, contentDescription: String) {
    val colors = memeColors()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var t by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val start = withFrameMillis { it }
            while (isActive) {
                withFrameMillis { now -> t = memePhase(now - start, CoolMeme.PERIOD_MS) }
            }
        }
    }
    Canvas(modifier.semantics { this.contentDescription = contentDescription }) {
        drawMeme(CoolMeme.frame(t), colors)
    }
}
