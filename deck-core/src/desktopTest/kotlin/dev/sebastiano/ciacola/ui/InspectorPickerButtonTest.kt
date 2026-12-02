package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.theme.dropdownStyle
import org.jetbrains.jewel.ui.component.Text

/** The one outlined picker for values that open their own popover, such as colours (#149). */
@OptIn(ExperimentalTestApi::class)
class InspectorPickerButtonTest {

    @Test
    fun itFillsTheRowsControlColumnAndOpensOnClick() = runComposeUiTest {
        var opens = 0
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Column(Modifier.width(320.dp)) {
                    InspectorRow(label = "Style") { Box(Modifier.weight(1f).height(24.dp).testTag("style")) }
                    InspectorRow(label = "Color") {
                        InspectorPickerButton(
                            onClick = { opens++ },
                            contentDescription = "Choose color",
                            modifier = Modifier.weight(1f).testTag("picker"),
                        ) { Text("Foreground") }
                    }
                }
            }
        }
        val style = onNodeWithTag("style", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val picker = onNodeWithTag("picker", useUnmergedTree = true)
        val bounds = picker.fetchSemanticsNode().boundsInRoot
        assertEquals(style.left, bounds.left)
        assertEquals(style.right, bounds.right)
        assertEquals(24f, bounds.height / density.density, 0.5f)
        assertEquals(Role.DropdownList, picker.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Role))
        picker.performClick()
        waitForIdle()
        assertEquals(1, opens)
    }

    @Test
    fun aReadOnlyDeckDisablesIt() = runComposeUiTest {
        setContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalInspectorEnabled provides false) {
                    InspectorPickerButton(onClick = {}, modifier = Modifier.width(120.dp).testTag("picker")) { Text("Foreground") }
                }
            }
        }
        onNodeWithTag("picker", useUnmergedTree = true).assertIsNotEnabled()
    }

    @Test
    fun focusShowsTheDropdownsFocusedBorderLikeJewelsDropdown() = runComposeUiTest {
        var focused: Color = Color.Unspecified
        var resting: Color = Color.Unspecified
        setContent {
            CiacolaJewelTheme(isDark = true) {
                focused = JewelTheme.dropdownStyle.colors.borderFocused
                resting = JewelTheme.dropdownStyle.colors.border
                Box(Modifier.padding(8.dp)) {
                    InspectorPickerButton(onClick = {}, modifier = Modifier.width(120.dp).testTag("picker")) { Text("Foreground") }
                }
            }
        }
        val picker = onNodeWithTag("picker", useUnmergedTree = true)
        fun topBorder(): Color = picker.captureToImage().toPixelMap().let { it[it.width / 2, 0] }
        assertClose(resting, topBorder(), "at rest the border is the dropdown's border")

        picker.requestFocus()
        waitForIdle()
        picker.assertIsFocused()
        assertClose(focused, topBorder(), "focused (Tab) the border is the dropdown's focused border")
    }

    private fun assertClose(expected: Color, actual: Color, message: String) {
        val close = abs(expected.red - actual.red) < 0.08f && abs(expected.green - actual.green) < 0.08f &&
            abs(expected.blue - actual.blue) < 0.08f
        assertTrue(close, "$message: expected $expected, was $actual")
    }
}
