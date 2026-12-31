package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.ZeroCornerSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import java.awt.Shape
import kotlin.test.Test
import kotlin.test.assertEquals
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.LocalPopupRenderer
import org.jetbrains.jewel.ui.component.PopupRenderer
import org.jetbrains.jewel.ui.theme.popupContainerStyle
import org.jetbrains.jewel.ui.theme.tooltipStyle

@OptIn(ExperimentalTestApi::class)
class PopupWindowBorderTest {
    private class Edge(val drawn: Color, val menu: Color, val tooltip: Color)

    /** The colour in the middle of the left edge of a green popup, and the border colours of the theme. */
    private fun edge(
        osName: String,
        focusable: Boolean = true,
        cornerSize: CornerSize = CornerSize(8.dp),
        windowShape: ((IntSize) -> Shape)? = null,
    ): Edge {
        lateinit var result: Edge
        runComposeUiTest {
            var menu = Color.Unspecified
            var tooltip = Color.Unspecified
            setContent {
                CiacolaJewelTheme(isDark = true) {
                    menu = JewelTheme.popupContainerStyle.colors.border
                    tooltip = JewelTheme.tooltipStyle.colors.border
                    CompositionLocalProvider(LocalPopupRenderer provides InPlaceRenderer) {
                        ProvidePopupWindowBorders(osName) {
                            Box(Modifier.testTag("popup")) {
                                LocalPopupRenderer.current.Popup(
                                    popupPositionProvider = NoPosition,
                                    properties = PopupProperties(focusable = focusable),
                                    onDismissRequest = { _: InputMode -> },
                                    onPreviewKeyEvent = null,
                                    onKeyEvent = null,
                                    cornerSize = cornerSize,
                                    windowShape = windowShape,
                                ) { Box(Modifier.size(100.dp, 60.dp).background(Color.Green)) }
                            }
                        }
                    }
                }
            }
            val pixels = onNodeWithTag("popup").captureToImage().toPixelMap()
            assertEquals(Color.Green, pixels[pixels.width / 2, pixels.height / 2], "the content is not covered")
            result = Edge(pixels[0, pixels.height / 2], menu, tooltip)
        }
        return result
    }

    @Test
    fun menusAndTooltipsHaveABorderOnWindowsAndLinux() {
        for (os in listOf("Windows 11", "Linux")) {
            edge(os).let { assertEquals(it.menu, it.drawn, "a menu on $os") }
            edge(os, focusable = false).let { assertEquals(it.tooltip, it.drawn, "a tooltip on $os") }
        }
    }

    @Test
    fun macOsAndPopupsWithTheirOwnShapeStayAsTheyAre() {
        assertEquals(Color.Green, edge("Mac OS X").drawn)
        assertEquals(Color.Green, edge("Windows 11", cornerSize = ZeroCornerSize).drawn)
        assertEquals(Color.Green, edge("Windows 11", windowShape = { java.awt.Rectangle(it.width, it.height) }).drawn)
    }

    private object NoPosition : PopupPositionProvider {
        override fun calculatePosition(
            anchorBounds: IntRect,
            windowSize: IntSize,
            layoutDirection: LayoutDirection,
            popupContentSize: IntSize,
        ): IntOffset = IntOffset.Zero
    }

    /** Draws a popup where it is called. */
    private object InPlaceRenderer : PopupRenderer {
        @Composable
        override fun Popup(
            popupPositionProvider: PopupPositionProvider,
            properties: PopupProperties,
            onDismissRequest: ((InputMode) -> Unit)?,
            onPreviewKeyEvent: ((KeyEvent) -> Boolean)?,
            onKeyEvent: ((KeyEvent) -> Boolean)?,
            cornerSize: CornerSize,
            content: @Composable () -> Unit,
        ) = content()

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
        ) = content()
    }
}
