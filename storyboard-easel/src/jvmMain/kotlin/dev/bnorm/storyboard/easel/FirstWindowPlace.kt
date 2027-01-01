package dev.bnorm.storyboard.easel

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import java.awt.GraphicsConfiguration
import java.awt.GraphicsEnvironment
import java.awt.Toolkit

/**
 * Call this where a window opens, before the window itself. The system chooses the place of a window that has none yet,
 * but it does not make the window smaller. On a small screen, or with large display scaling, the right and bottom parts
 * would be out of reach. So such a window gets a place and a size on the screen ([fitFirstWindow]).
 */
@Composable
internal fun OpenInsideScreen(state: WindowState, usableScreen: () -> Rect? = ::mainUsableScreen) {
    // Not in an effect: the window is created with the place that this composition gives it.
    remember(state) {
        if (!state.position.isSpecified) {
            usableScreen()?.let { fitFirstWindow(state.size, it) }?.let { (position, size) ->
                state.position = position
                state.size = size
            }
        }
    }
}

/**
 * The bounds for a new window of [size] on the screen part [usable]: in the middle, and no larger than it. `null` when
 * the window is small enough for any place that the system can choose.
 */
internal fun fitFirstWindow(size: DpSize, usable: Rect): Pair<WindowPosition, DpSize>? {
    val hasRoom = size.width.value + SYSTEM_PLACE_OFFSET <= usable.width &&
        size.height.value + SYSTEM_PLACE_OFFSET <= usable.height
    if (hasRoom || usable.isEmpty) return null
    val width = size.width.value.coerceAtMost(usable.width)
    val height = size.height.value.coerceAtMost(usable.height)
    val position = WindowPosition(
        x = (usable.left + (usable.width - width) / 2).dp,
        y = (usable.top + (usable.height - height) / 2).dp,
    )
    return position to DpSize(width.dp, height.dp)
}

/** The part of this screen without the menu bar, the Dock or the taskbar. */
internal fun GraphicsConfiguration.usableBounds(): Rect {
    val insets = Toolkit.getDefaultToolkit().getScreenInsets(this)
    return Rect(
        left = (bounds.x + insets.left).toFloat(),
        top = (bounds.y + insets.top).toFloat(),
        right = (bounds.x + bounds.width - insets.right).toFloat(),
        bottom = (bounds.y + bounds.height - insets.bottom).toFloat(),
    )
}

/** The system opens new windows on the main screen. */
private fun mainUsableScreen(): Rect? {
    if (GraphicsEnvironment.isHeadless()) return null
    return GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration?.usableBounds()
}

/** How far from the corner of the screen the system can open a window. Windows moves each new one a little more. */
private const val SYSTEM_PLACE_OFFSET = 100f
