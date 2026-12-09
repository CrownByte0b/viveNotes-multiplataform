package com.vivenotes.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/**
 * A deliberate leftward swipe puts away a pane docked on the left. A finger does it as on Android;
 * so does the mouse: press over the pane, drag to the left and let go.
 */
internal fun Modifier.swipeLeft(onSwipeLeft: () -> Unit): Modifier =
    swipeHorizontally(TOWARDS_START, mouse = true, onSwipeLeft)

/**
 * The mirror of [swipeLeft], for a pane docked on the right: it leaves the way it came in. A finger
 * only: those panes hold text fields and sliders, where a mouse drag selects or slides.
 */
internal fun Modifier.swipeRight(onSwipeRight: () -> Unit): Modifier =
    swipeHorizontally(TOWARDS_END, mouse = false, onSwipeRight)

/**
 * Android's `SwipeToHide`, for a finger and, where [mouse] allows, the primary mouse button.
 *
 * Only drags nothing inside claimed arrive here — the panes' vertical scrolling, a row's reorder
 * grip and a slider all take theirs first — and the swipe must cover [SWIPE_DISTANCE] the right way.
 */
private fun Modifier.swipeHorizontally(direction: Float, mouse: Boolean, onSwipe: () -> Unit): Modifier =
    pointerInput(direction, mouse, onSwipe) {
        val threshold = SWIPE_DISTANCE.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var distance = 0f
            val drag = when {
                down.type == PointerType.Touch ->
                    awaitHorizontalTouchSlopOrCancellation(down.id) { change, overSlop ->
                        change.consume()
                        distance += overSlop
                    }
                mouse && down.type == PointerType.Mouse && currentEvent.buttons.isPrimaryPressed ->
                    awaitMouseSlop(down, viewConfiguration.touchSlop)?.also { distance = it.second }?.first
                else -> null
            } ?: return@awaitEachGesture
            val finished = horizontalDrag(drag.id) { change ->
                distance += change.positionChange().x
                change.consume()
            }
            if (finished && distance * direction >= threshold) onSwipe()
        }
    }

/**
 * Waits for the pressed mouse to move [slop] sideways, further than up or down, before claiming the
 * drag. Compose's own slop for a mouse is an eighth of a dp, so a row clicked with a pixel's jiggle
 * would be taken for a swipe and lose its click. Returns the claimed change and the sideways
 * distance from the press, or null for a click, a vertical drag or a drag something inside took.
 */
private suspend fun AwaitPointerEventScope.awaitMouseSlop(
    down: PointerInputChange,
    slop: Float,
): Pair<PointerInputChange, Float>? {
    var moved = Offset.Zero
    while (true) {
        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return null
        if (change.isConsumed || !change.pressed) return null
        moved += change.positionChange()
        when {
            abs(moved.x) >= slop && abs(moved.x) > abs(moved.y) -> {
                change.consume()
                return change to moved.x
            }
            abs(moved.y) >= slop -> return null
        }
    }
}

private val SWIPE_DISTANCE = 64.dp
private const val TOWARDS_START = -1f
private const val TOWARDS_END = 1f
