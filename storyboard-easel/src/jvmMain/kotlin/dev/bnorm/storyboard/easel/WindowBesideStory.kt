package dev.bnorm.storyboard.easel

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import java.awt.Toolkit
import java.awt.Window

/** Where the Story window is, and the part of its screen without the menu bar, the Dock or the taskbar. */
internal data class StoryPlace(val story: Rect, val usableScreen: Rect)

internal fun Window.storyPlace(): StoryPlace? {
    val config = graphicsConfiguration ?: return null
    val screen = config.bounds
    val insets = Toolkit.getDefaultToolkit().getScreenInsets(config)
    return StoryPlace(
        story = Rect(x.toFloat(), y.toFloat(), (x + width).toFloat(), (y + height).toFloat()),
        usableScreen = Rect(
            left = (screen.x + insets.left).toFloat(),
            top = (screen.y + insets.top).toFloat(),
            right = (screen.x + screen.width - insets.right).toFloat(),
            bottom = (screen.y + screen.height - insets.bottom).toFloat(),
        ),
    )
}

/**
 * Call this where a window opens, before the window itself. A window that has no place yet gets one
 * next to the Story window ([placeBesideStory]). A window with a place keeps it.
 */
@Composable
internal fun OpenBesideStory(state: WindowState, minimumSize: DpSize?, storyPlace: () -> StoryPlace?) {
    // Not in an effect: the window is created with the place that this composition gives it.
    remember(state) {
        if (!state.position.isSpecified) {
            storyPlace()?.let { place ->
                val (position, size) = placeBesideStory(place, state.size, minimumSize ?: state.size)
                state.position = position
                state.size = size
            }
        }
    }
}

/**
 * The bounds for a window of [size] next to the Story window: on its right if the window fits there,
 * else on its left. It gets narrower, down to [minimumSize], before it covers anything. When neither
 * side has room, it opens in its [minimumSize] in a bottom corner of the screen, on the side with more
 * room, so that it covers as little of the slide as possible.
 */
internal fun placeBesideStory(place: StoryPlace, size: DpSize, minimumSize: DpSize): Pair<WindowPosition, DpSize> {
    val (story, screen) = place
    val narrowest = minimumSize.width.value.coerceAtMost(size.width.value)
    val roomRight = screen.right - story.right - GAP
    val roomLeft = story.left - screen.left - GAP
    val beside = listOf(size.width.value, narrowest).firstOrNull { it <= roomRight || it <= roomLeft }

    val width: Float
    val height: Float
    val x: Float
    val y: Float
    if (beside != null) {
        val onRight = beside <= roomRight
        width = size.width.value.coerceAtMost(if (onRight) roomRight else roomLeft)
        height = size.height.value.coerceAtMost(screen.height)
        x = if (onRight) story.right + GAP else story.left - GAP - width
        y = story.top
    } else {
        width = narrowest.coerceAtMost(screen.width)
        height = minOf(minimumSize.height.value, size.height.value, screen.height)
        x = if (roomRight >= roomLeft) screen.right - width else screen.left
        y = screen.bottom - height
    }
    val position = WindowPosition(
        x = x.coerceIn(screen.left, screen.right - width).dp,
        y = y.coerceIn(screen.top, screen.bottom - height).dp,
    )
    return position to DpSize(width.dp, height.dp)
}

/** The space between the two windows. */
private const val GAP = 8f
