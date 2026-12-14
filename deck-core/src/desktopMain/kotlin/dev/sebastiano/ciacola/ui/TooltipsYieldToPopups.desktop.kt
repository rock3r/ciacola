package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.shape.CornerSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import java.awt.Shape
import org.jetbrains.jewel.foundation.JewelFlags
import org.jetbrains.jewel.ui.component.LocalPopupRenderer
import org.jetbrains.jewel.ui.component.PopupRenderer

/**
 * Hides hover tooltips while a menu or another focusable popup is open, as IntelliJ does.
 *
 * Jewel's `Tooltip` hides only on a press inside its control, or when the pointer leaves the
 * control. It does not know about other popups. So in Studio:
 * - a tooltip that is showing stays on screen when a menu opens from the keyboard (`Shift+F10` on a
 *   Layers row), next to or under the menu;
 * - after a click opens a menu, the next pointer move over the control starts the tooltip again, and
 *   it opens on top of the menu (the timeline header's `+`, a split button's arrow).
 *
 * With [JewelFlags.useCustomPopupRenderer] on, as in the app, every Jewel popup goes through
 * [LocalPopupRenderer]. This wraps that renderer once per window. While a focusable popup is open,
 * a passive popup (one that does not take the keyboard, such as a tooltip) at the same popup level
 * or below it does not open, and one that is open closes through its own dismiss callback, so the
 * tooltip's state stays in step. A passive popup inside the menu is one level deeper, so a tooltip
 * on a menu row still shows.
 *
 * Call sites need nothing: they keep using stock Jewel `Tooltip`, `PopupMenu` and split buttons.
 */
@Composable
fun ProvideTooltipsYieldToPopups(content: @Composable () -> Unit) {
    val delegate = LocalPopupRenderer.current
    val openPopups = remember { OpenFocusablePopups() }
    val renderer = remember(delegate, openPopups) { TooltipsYieldToPopupsRenderer(delegate, openPopups) }
    CompositionLocalProvider(LocalPopupRenderer provides renderer, content = content)
}

/**
 * How many popups hold this composition: 0 in a window, 1 inside a menu or popover opened from it,
 * and so on.
 */
internal val LocalPopupLevel = staticCompositionLocalOf { 0 }

/** The focusable popups open in one window, by the popup level each one was opened from. */
@Stable
class OpenFocusablePopups {
    private val levels = mutableStateListOf<Int>()

    /** Records a focusable popup opened from [level]. Pair it with [closed]. */
    fun opened(level: Int) {
        levels += level
    }

    fun closed(level: Int) {
        levels.remove(level)
    }

    /**
     * Whether a passive popup opened from [level] must stay hidden: a focusable popup is open from
     * the same level or from a deeper one, so it is in front of everything at [level].
     */
    fun hidePassivePopupAt(level: Int): Boolean = levels.any { it >= level }
}

/** The [PopupRenderer] that [ProvideTooltipsYieldToPopups] installs over the window's own [delegate]. */
internal class TooltipsYieldToPopupsRenderer(
    private val delegate: PopupRenderer,
    private val openPopups: OpenFocusablePopups,
) : PopupRenderer {

    @Composable
    override fun Popup(
        popupPositionProvider: PopupPositionProvider,
        properties: PopupProperties,
        onDismissRequest: ((InputMode) -> Unit)?,
        onPreviewKeyEvent: ((KeyEvent) -> Boolean)?,
        onKeyEvent: ((KeyEvent) -> Boolean)?,
        cornerSize: CornerSize,
        content: @Composable () -> Unit,
    ) {
        Popup(popupPositionProvider, properties, onDismissRequest, onPreviewKeyEvent, onKeyEvent, cornerSize, null, content)
    }

    @Composable
    override fun Popup(
        popupPositionProvider: PopupPositionProvider,
        properties: PopupProperties,
        onDismissRequest: ((InputMode) -> Unit)?,
        onPreviewKeyEvent: ((KeyEvent) -> Boolean)?,
        onKeyEvent: ((KeyEvent) -> Boolean)?,
        cornerSize: CornerSize,
        windowShape: ((IntSize) -> Shape)?,
        content: @Composable () -> Unit,
    ) {
        val level = LocalPopupLevel.current
        if (properties.focusable) {
            DisposableEffect(openPopups, level) {
                openPopups.opened(level)
                onDispose { openPopups.closed(level) }
            }
        } else if (openPopups.hidePassivePopupAt(level)) {
            // Close it through its owner, so a tooltip does not think it is still showing.
            val dismiss by rememberUpdatedState(onDismissRequest)
            LaunchedEffect(Unit) { dismiss?.invoke(InputMode.Touch) }
            return
        }
        delegate.Popup(
            popupPositionProvider = popupPositionProvider,
            properties = properties,
            onDismissRequest = onDismissRequest,
            onPreviewKeyEvent = onPreviewKeyEvent,
            onKeyEvent = onKeyEvent,
            cornerSize = cornerSize,
            windowShape = windowShape,
        ) {
            CompositionLocalProvider(LocalPopupLevel provides level + 1, content = content)
        }
    }
}
