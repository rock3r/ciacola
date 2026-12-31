package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import java.awt.Shape
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.jetbrains.jewel.foundation.JewelFlags
import org.jetbrains.jewel.ui.component.LocalPopupRenderer
import org.jetbrains.jewel.ui.component.PopupMenu
import org.jetbrains.jewel.ui.component.PopupRenderer
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip

@OptIn(ExperimentalTestApi::class, ExperimentalFoundationApi::class)
class TooltipsYieldToPopupsTest {

    @Test
    fun aFocusablePopupHidesPassivePopupsAtItsLevelAndBelowButNotInsideIt() {
        val popups = OpenFocusablePopups()
        assertFalse(popups.hidePassivePopupAt(0), "with nothing open, a tooltip in the window shows")

        popups.opened(0)
        assertTrue(popups.hidePassivePopupAt(0), "a menu opened from the window hides the window's tooltips")
        assertFalse(popups.hidePassivePopupAt(1), "a tooltip on a row of that menu still shows")

        popups.opened(1)
        assertTrue(popups.hidePassivePopupAt(1), "a submenu hides the tooltips of the menu it opened from")
        popups.closed(1)
        assertFalse(popups.hidePassivePopupAt(1))

        popups.closed(0)
        assertFalse(popups.hidePassivePopupAt(0), "once the menu closes, tooltips show again")
    }

    @Test
    fun aJewelTooltipClosesWhenAMenuOpensAndStaysClosedWhileItIsOpen() = withCustomPopupRenderer {
        runComposeUiTest {
            var menuOpen by mutableStateOf(false)
            setContent {
                CiacolaJewelTheme(isDark = false) {
                    // Draws each popup in place, so the test sees which popups the wrapper lets through.
                    CompositionLocalProvider(LocalPopupRenderer provides InPlacePopupRenderer) {
                        ProvideTooltipsYieldToPopups {
                            Column {
                                Tooltip(tooltip = { Text("Control tip") }) {
                                    Box(Modifier.size(120.dp, 32.dp).testTag("control"))
                                }
                                if (menuOpen) {
                                    PopupMenu(onDismissRequest = { false }, horizontalAlignment = Alignment.Start) {
                                        passiveItem {
                                            Tooltip(tooltip = { Text("Row tip") }) {
                                                Text("Menu row", Modifier.testTag("menu-row"))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            onNodeWithTag("control").performMouseInput { moveTo(center) }
            mainClock.advanceTimeBy(TOOLTIP_WAIT_MS)
            onNodeWithText("Control tip").assertIsDisplayed()

            menuOpen = true
            waitForIdle()
            onNodeWithText("Control tip").assertDoesNotExist()

            // A move over the control starts Jewel's show timer again: the tooltip must not come back.
            onNodeWithTag("control").performMouseInput { moveBy(Offset(2f, 0f)) }
            mainClock.advanceTimeBy(TOOLTIP_WAIT_MS)
            onNodeWithText("Control tip").assertDoesNotExist()

            onNodeWithTag("menu-row").performMouseInput { moveTo(center) }
            mainClock.advanceTimeBy(TOOLTIP_WAIT_MS)
            onNodeWithText("Row tip").assertIsDisplayed()

            menuOpen = false
            waitForIdle()
            onNodeWithTag("control").performMouseInput { moveTo(center) }
            mainClock.advanceTimeBy(TOOLTIP_WAIT_MS)
            onNodeWithText("Control tip").assertIsDisplayed()
        }
    }

    @Test
    fun aTooltipDoesNotOpenWhileAnotherWindowIsActive() = withCustomPopupRenderer {
        runComposeUiTest {
            var isActive = true
            setContent {
                CiacolaJewelTheme(isDark = false) {
                    CompositionLocalProvider(LocalPopupRenderer provides InPlacePopupRenderer) {
                        ProvideTooltipsYieldToPopups({ isActive }) {
                            Tooltip(tooltip = { Text("Control tip") }) {
                                Box(Modifier.size(120.dp, 32.dp).testTag("control"))
                            }
                        }
                    }
                }
            }
            // A click on the control opens another window, and the pointer stays there.
            isActive = false
            onNodeWithTag("control").performMouseInput { moveTo(center) }
            mainClock.advanceTimeBy(TOOLTIP_WAIT_MS)
            onNodeWithText("Control tip").assertDoesNotExist()

            isActive = true
            onNodeWithTag("control").performMouseInput { moveBy(Offset(2f, 0f)) }
            mainClock.advanceTimeBy(TOOLTIP_WAIT_MS)
            onNodeWithText("Control tip").assertIsDisplayed()
        }
    }

    private fun withCustomPopupRenderer(block: () -> Unit) {
        val previous = JewelFlags.useCustomPopupRenderer
        JewelFlags.useCustomPopupRenderer = true
        try {
            block()
        } finally {
            JewelFlags.useCustomPopupRenderer = previous
        }
    }

    private object InPlacePopupRenderer : PopupRenderer {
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
            Box { content() }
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
            Box { content() }
        }
    }

    private companion object {
        /** Longer than Jewel's tooltip show delay. */
        const val TOOLTIP_WAIT_MS = 1_500L
    }
}
