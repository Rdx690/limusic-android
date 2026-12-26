package com.simohypers.limusic.ui.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.simohypers.limusic.ui.theme.LocalIsDarkTheme
import com.simohypers.limusic.ui.theme.rounded

/**
 * A lightweight liquid-glass surface for Fluid Flux and the VFX chrome.
 *
 * The highlight, translucent tint and coloured edge are drawn by Compose rather than a full-screen
 * blur pass. That keeps the same visual language on Android 8–11, where native blur is unavailable
 * or expensive, and avoids putting a permanent blur over every scrolling list. Callers can supply
 * [brush] for a gently animated brand gradient.
 */
@Composable
fun Modifier.fluidGlass(
    shape: Shape = rounded(20.dp),
    tint: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    accent: Color = MaterialTheme.colorScheme.primary,
    elevation: Dp = 8.dp,
    brush: Brush? = null,
): Modifier {
    val dark = LocalIsDarkTheme.current
    val highlight = if (dark) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.72f)
    val edgeShade = if (dark) Color.Black.copy(alpha = 0.24f) else Color.Black.copy(alpha = 0.08f)
    // Reuse the shaders while the theme is unchanged. Creating gradient objects on every
    // recomposition adds avoidable work to lists and the mini player.
    val glassBrush =
        remember(brush, highlight, tint, accent, dark) {
            brush
                ?: Brush.linearGradient(
                    colors =
                        listOf(
                            highlight,
                            tint.copy(alpha = 0.88f),
                            accent.copy(alpha = if (dark) 0.14f else 0.08f),
                        ),
                    start = Offset.Zero,
                    end = Offset.Infinite,
                )
        }
    val borderBrush =
        remember(highlight, edgeShade) {
            Brush.linearGradient(
                colors = listOf(highlight, Color.White.copy(alpha = 0.08f), edgeShade),
                start = Offset.Zero,
                end = Offset.Infinite,
            )
        }
    return this
        .shadow(elevation, shape, clip = false)
        .clip(shape)
        .background(glassBrush, shape)
        .border(
            width = 1.dp,
            brush = borderBrush,
            shape = shape,
        )
}

/**
 * A small, non-blocking press response for custom buttons and artwork.
 *
 * The gesture observer never consumes the event, so it can sit beside [Modifier.clickable] without
 * stealing taps or scrolls. The spring is intentionally restrained: enough to feel fluid, without
 * the large inflate effect used by the immersive Apple-style player.
 */
@Composable
fun Modifier.fluxPress(pressedScale: Float = 0.96f): Modifier {
    var pressed by remember { mutableStateOf(false) }
    val scale by
        animateFloatAsState(
            targetValue = if (pressed) pressedScale else 1f,
            animationSpec = spring(dampingRatio = 0.82f, stiffness = 420f),
            label = "fluxPress",
        )
    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }.pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                pressed = true
                try {
                    waitForUpOrCancellation()
                } finally {
                    pressed = false
                }
            }
        }
}
