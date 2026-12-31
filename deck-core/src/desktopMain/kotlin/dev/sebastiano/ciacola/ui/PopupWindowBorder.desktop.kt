package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.ZeroCornerSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import java.awt.Shape
import org.jetbrains.jewel.foundation.JewelFlags
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.LocalPopupRenderer
import org.jetbrains.jewel.ui.component.PopupRenderer
import org.jetbrains.jewel.ui.theme.popupContainerStyle
import org.jetbrains.jewel.ui.theme.tooltipStyle

/**
 * Draws the border of menus, drop-down lists and tooltips on Windows and Linux.
 *
 * With [JewelFlags.useCustomPopupRenderer], each popup is a window of its own, and Jewel leaves the border to the
 * system. macOS separates such a window from the one behind it. On Windows nothing does, and a dark list on a dark
 * panel has no visible edge.
 *
 * This wraps the window's own [LocalPopupRenderer]. A popup without rounded corners, or with a shape of its own, is
 * not one of Jewel's containers, and stays as it is.
 */
@Composable
internal fun ProvidePopupWindowBorders(
    osName: String = System.getProperty("os.name").orEmpty(),
    content: @Composable () -> Unit,
) {
    val delegate = LocalPopupRenderer.current
    val renderer = remember(delegate, osName) { if (osName.startsWith("Mac")) delegate else BorderedPopupRenderer(delegate) }
    CompositionLocalProvider(LocalPopupRenderer provides renderer, content = content)
}

private class BorderedPopupRenderer(private val delegate: PopupRenderer) : PopupRenderer {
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
        delegate.Popup(
            popupPositionProvider = popupPositionProvider,
            properties = properties,
            onDismissRequest = onDismissRequest,
            onPreviewKeyEvent = onPreviewKeyEvent,
            onKeyEvent = onKeyEvent,
            cornerSize = cornerSize,
            windowShape = windowShape,
        ) {
            if (cornerSize == ZeroCornerSize || windowShape != null) {
                content()
            } else {
                Box(propagateMinConstraints = true) {
                    content()
                    // Over the content, which has a background of its own. It takes no room and no clicks.
                    val container = JewelTheme.popupContainerStyle
                    val tooltip = JewelTheme.tooltipStyle
                    val width = if (properties.focusable) container.metrics.borderWidth else tooltip.metrics.borderWidth
                    val color = if (properties.focusable) container.colors.border else tooltip.colors.border
                    Box(Modifier.matchParentSize().border(width, color, RoundedCornerShape(cornerSize)))
                }
            }
        }
    }
}
