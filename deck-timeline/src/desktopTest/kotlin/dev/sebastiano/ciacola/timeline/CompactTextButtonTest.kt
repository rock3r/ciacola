package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import kotlin.test.Test
import kotlin.test.assertEquals
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.theme.outlinedButtonStyle

/**
 * [CompactTextButton] is a stock Jewel outlined button in Jewel's slim metrics (#152): as tall as
 * the 24 dp inspector rows, still a click target and still a Tab stop that Enter presses.
 */
@OptIn(ExperimentalTestApi::class)
class CompactTextButtonTest {

    @Test
    fun `the button is 24 dp tall in both chromes`() {
        for (isDark in listOf(true, false)) {
            runComposeUiTest {
                setContent {
                    CiacolaJewelTheme(isDark = isDark) {
                        CompactTextButton("Copy Animations", {}, "copy")
                    }
                }
                onNodeWithTag("copy").assertHeightIsEqualTo(STUDIO_CONTROL_HEIGHT)
            }
        }
    }

    @Test
    fun `a click and an Enter on the focused button both run the command`() = runComposeUiTest {
        var copies = 0
        var pastes = 0
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Row {
                    CompactTextButton("Copy Animations", { copies++ }, "copy")
                    CompactTextButton("Paste Animations", { pastes++ }, "paste")
                }
            }
        }
        onNodeWithTag("copy").performClick()
        waitForIdle()
        assertEquals(1, copies)

        onNodeWithTag("copy").requestFocus()
        onNodeWithTag("copy").assertIsFocused()
        onNodeWithTag("copy").performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        onNodeWithTag("paste").assertIsFocused()
        onNodeWithTag("paste").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(1, pastes, "Enter presses the focused button")
        assertEquals(1, copies)
    }

    @Test
    fun `a read-only inspector disables commands that edit the deck, not those that only navigate`() = runComposeUiTest {
        setContent {
            CiacolaJewelTheme(isDark = false) {
                CompositionLocalProvider(LocalInspectorEnabled provides false) {
                    Row {
                        CompactTextButton("Reset", {}, "reset")
                        CompactTextButton("Open loop timeline", {}, "open", editsDeck = false)
                    }
                }
            }
        }
        onNodeWithTag("reset").assertIsNotEnabled()
        onNodeWithTag("open").assertIsEnabled()
        onNodeWithTag("open").assertHeightIsEqualTo(STUDIO_CONTROL_HEIGHT)
    }

    @Test
    fun `the slim style keeps the theme's outlined colours`() = runComposeUiTest {
        var sameColors = false
        setContent {
            CiacolaJewelTheme(isDark = true) {
                val slim = rememberSlimOutlinedButtonStyle()
                sameColors = slim.colors == JewelTheme.outlinedButtonStyle.colors
            }
        }
        waitForIdle()
        assertEquals(true, sameColors)
    }
}
