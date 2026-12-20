package com.rkd.audiobasics.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer

/**
 * Old cassette / CD player display: while [paused], the element blinks (half a second on, half a second
 * off). When not paused it is a plain solid element and nothing animates.
 *
 * The animated value is read inside graphicsLayer, so only the draw step runs on each frame; the
 * composable that uses this is not recomposed by the blink.
 */
@Composable
fun Modifier.pausedBlink(paused: Boolean): Modifier {
    val blink: State<Float>? = if (paused) {
        rememberInfiniteTransition(label = "pausedBlink").animateFloat(
            initialValue = 1f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = keyframes {
                    durationMillis = 1000
                    1f at 0
                    1f at 499
                    0f at 500
                    0f at 999
                },
                repeatMode = RepeatMode.Restart
            ),
            label = "pausedBlinkAlpha"
        )
    } else null
    return this.graphicsLayer { alpha = blink?.value ?: 1f }
}
