package com.limcore.desktop.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The desktop app's own motion: quick starts, long soft landings. */
object Motion {
    /** Things arriving: fast out of the gate, settling gently. */
    val Arrive = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)

    /** Things leaving: they just get out of the way. */
    val Leave = CubicBezierEasing(0.4f, 0f, 1f, 1f)

    const val PAGE_IN = 360
    const val PAGE_OUT = 140
}

/**
 * Switching sections of the rail: the old page steps back (shrinks a touch and fades), the
 * new one rises into place from the side of the rail it came from ([direction] > 0: from
 * below, the section is further down the rail).
 */
fun <S> AnimatedContentTransitionScope<S>.sectionTransition(direction: Int): ContentTransform {
    val enter = fadeIn(tween(Motion.PAGE_IN - 100, delayMillis = 60, easing = Motion.Arrive)) +
        slideInVertically(tween(Motion.PAGE_IN, delayMillis = 40, easing = Motion.Arrive)) { h -> direction * h / 22 } +
        scaleIn(tween(Motion.PAGE_IN, delayMillis = 40, easing = Motion.Arrive), initialScale = 0.985f)
    val exit = fadeOut(tween(Motion.PAGE_OUT, easing = Motion.Leave)) +
        scaleOut(tween(Motion.PAGE_OUT, easing = Motion.Leave), targetScale = 0.97f)
    return (enter togetherWith exit).using(SizeTransform(clip = false))
}

/**
 * Going deeper into settings: the page slides in from the right over a fading parent;
 * coming back, the parent returns from the left.
 */
fun <S> AnimatedContentTransitionScope<S>.drillTransition(forward: Boolean): ContentTransform {
    val sign = if (forward) 1 else -1
    val enter = fadeIn(tween(260, delayMillis = 40, easing = Motion.Arrive)) +
        slideInHorizontally(tween(Motion.PAGE_IN, easing = Motion.Arrive)) { w -> sign * w / 10 }
    val exit = fadeOut(tween(Motion.PAGE_OUT, easing = Motion.Leave)) +
        slideOutHorizontally(tween(220, easing = Motion.Leave)) { w -> -sign * w / 24 }
    return (enter togetherWith exit).using(SizeTransform(clip = false))
}

/** Hands out entrance order to the blocks of one page, so they arrive one after another. */
class Stagger {
    private var next = 0
    fun take(): Int = next++
}

val LocalStagger = compositionLocalOf<Stagger?> { null }

/**
 * A block of a page (a settings group, its title) fading up into place when the page
 * opens, a little after the block above it.
 */
@Composable
fun Modifier.entrance(): Modifier {
    val stagger = LocalStagger.current ?: return this
    val index = remember { stagger.take() }
    val alpha = remember { Animatable(0f) }
    val offset = remember { Animatable(1f) }
    val lift = with(LocalDensity.current) { 14.dp.toPx() }
    LaunchedEffect(Unit) {
        delay(40L + 35L * index.coerceAtMost(10))
        launch { alpha.animateTo(1f, tween(280, easing = Motion.Arrive)) }
        offset.animateTo(0f, tween(420, easing = Motion.Arrive))
    }
    return graphicsLayer {
        this.alpha = alpha.value
        translationY = offset.value * lift
    }
}

/**
 * Mouse-wheel scrolling that glides instead of jumping a notch at a time. Notches that come
 * while a glide is running add to where it is heading.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun Modifier.smoothWheel(state: androidx.compose.foundation.gestures.ScrollableState, step: androidx.compose.ui.unit.Dp = 56.dp): Modifier {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val stepPx = with(LocalDensity.current) { step.toPx() }
    val glide = remember { WheelGlide() }
    // Initial pass: the wheel is taken before the scrollable underneath would jump on its own.
    return this.onPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Scroll, androidx.compose.ui.input.pointer.PointerEventPass.Initial) { event ->
        val dy = event.changes.firstOrNull()?.scrollDelta?.y ?: return@onPointerEvent
        if (dy == 0f || event.keyboardModifiers.isCtrlPressed) return@onPointerEvent
        event.changes.forEach { it.consume() }
        glide.pending += dy * stepPx
        glide.job?.cancel()
        glide.job = scope.launch {
            val total = glide.pending
            var done = 0f
            state.scroll {
                Animatable(0f).animateTo(total, tween(260, easing = Motion.Arrive)) {
                    val delta = value - done
                    done = value
                    glide.pending -= delta
                    scrollBy(delta)
                }
            }
            glide.pending = 0f
        }
    }
}

private class WheelGlide {
    var pending = 0f
    var job: kotlinx.coroutines.Job? = null
}
