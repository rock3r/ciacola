package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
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
}
