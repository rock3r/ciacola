package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.theme.dropdownStyle

/** InspectorMenuComboBox keeps the 24dp look the deprecated Dropdown had in the inspector (#315). */
@OptIn(ExperimentalTestApi::class)
class InspectorComboBoxStyleTest {

    @Test
    fun aComboBoxIsAsTallAndAsFilledAsTheDropdownItReplaced() {
        for (dark in listOf(true, false)) runComposeUiTest {
            var dropdownBackground = Color.Unspecified
            setContent {
                CiacolaJewelTheme(isDark = dark) {
                    dropdownBackground = JewelTheme.dropdownStyle.colors.background
                    InspectorMenuComboBox(
                        labelContent = { Text("Body", Modifier.testTag("label")) },
                        modifier = Modifier.width(200.dp).testTag("combo"),
                        content = { selectableItem(selected = false, onClick = {}) { Text("Title") } },
                    )
                }
            }
            val node = onNodeWithTag("combo", useUnmergedTree = true).fetchSemanticsNode()
            assertEquals(24f, node.size.height / density.density, 0.5f, "24dp tall without a height modifier (dark=$dark)")
            // The background node reports its colour through a ColorProducer.
            val background = (node.config.firstOrNull { it.key.name == "BackgroundColor" }?.value as? ColorProducer)?.invoke()
            assertEquals(dropdownBackground, background, "the dropdown's background (dark=$dark)")
            val inset = onNodeWithTag("label", useUnmergedTree = true).fetchSemanticsNode().positionInRoot.x - node.positionInRoot.x
            assertEquals(6f, inset / density.density, 0.5f, "the label is inset as the dropdown's was (dark=$dark)")
        }
    }
}
