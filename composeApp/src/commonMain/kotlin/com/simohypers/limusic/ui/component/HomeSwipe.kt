package com.simohypers.limusic.ui.component

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/**
 * An edge-only horizontal gesture for Home. Left swipes open Search and right swipes open Library
 * through the supplied callbacks. Vertical scrolling and horizontal lists away from the edges are
 * left alone. The only visual feedback is a small edge stripe while dragging: there is no infinite
 * transition, full-screen blur, or animated backdrop to make scrolling expensive.
 */
@Composable
fun Modifier.homeEdgeSwipe(
    onSwipeLeft: () -> Unit,
    onSwipeRight: () -> Unit,
    edgeWidth: Dp = 20.dp,
    swipeThreshold: Dp = 88.dp,
): Modifier {
    val density = LocalDensity.current
    val edgePx = with(density) { edgeWidth.toPx() }
    val thresholdPx = with(density) { swipeThreshold.toPx() }
    val currentOnSwipeLeft by rememberUpdatedState(onSwipeLeft)
    val currentOnSwipeRight by rememberUpdatedState(onSwipeRight)
    var dragDistance by remember { mutableFloatStateOf(0f) }

    return this
        .drawWithContent {
            drawContent()
            val distance = dragDistance
            if (distance != 0f) {
                val stripeWidth = 3.dp.toPx()
                val direction = if (distance < 0f) -1 else 1
                val left = if (direction < 0) 0f else size.width - stripeWidth
                drawRect(
                    color = Color(0xFF35D6FF),
                    alpha = (abs(distance) / thresholdPx).coerceIn(0.08f, 0.38f),
                    topLeft = Offset(left, 0f),
                    size = Size(stripeWidth, size.height),
                )
            }
        }
        .pointerInput(edgePx, thresholdPx) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val startX = down.position.x
                val startsAtEdge = startX <= edgePx || startX >= size.width - edgePx
                if (!startsAtEdge) return@awaitEachGesture

                // Waiting for horizontal slop lets a vertical LazyColumn scroll cancel this gesture
                // instead of stealing the scroll from Home.
                val horizontal =
                    awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ ->
                        change.consume()
                    } ?: return@awaitEachGesture
                var totalDrag = horizontal.position.x - startX
                dragDistance = totalDrag
                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        totalDrag = change.position.x - startX
                        dragDistance = totalDrag
                        change.consume()
                        if (!change.pressed) break
                    }
                } finally {
                    dragDistance = 0f
                }
                if (abs(totalDrag) >= thresholdPx) {
                    if (totalDrag < 0f) currentOnSwipeLeft() else currentOnSwipeRight()
                }
            }
        }
}
