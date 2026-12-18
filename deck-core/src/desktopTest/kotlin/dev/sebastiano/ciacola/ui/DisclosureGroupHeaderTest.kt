package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The shared disclosure row (Insights "Advanced", Issues slide groups) is a stock Jewel group header (#152). */
@OptIn(ExperimentalTestApi::class)
class DisclosureGroupHeaderTest {

    @Test
    fun itIsAButtonThatReadsItsStateAndTogglesFromTheKeyboard() {
        for (dark in listOf(true, false)) runComposeUiTest {
            var expanded by mutableStateOf(false)
            setKeymapContent {
                CiacolaJewelTheme(isDark = dark) {
                    Column(Modifier.width(320.dp)) {
                        DisclosureGroupHeader(
                            title = "Advanced",
                            expanded = expanded,
                            onToggle = { expanded = !expanded },
                            modifier = Modifier.testTag("header"),
                            chevronTestTag = "chevron",
                        )
                    }
                }
            }
            val header = onNodeWithTag("header", useUnmergedTree = true)
            fun config() = header.fetchSemanticsNode().config
            assertEquals(Role.Button, config()[SemanticsProperties.Role])
            assertEquals("Collapsed", config()[SemanticsProperties.StateDescription])
            // A section title is a heading, so screen readers list it with the other headings.
            assertTrue(SemanticsProperties.Heading in config(), "the header is a heading")
            onNodeWithTag("chevron", useUnmergedTree = true).assertExists()
            // The chevron is an icon, not a ▸ or ▾ text glyph.
            for (glyph in listOf("▸", "▾", "▶", "▼")) {
                assertTrue(onAllNodesWithText(glyph, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
            }

            header.requestFocus()
            header.performKeyInput { pressKey(Key.Spacebar) }
            waitForIdle()
            assertEquals(true, expanded, "dark=$dark")
            assertEquals("Expanded", config()[SemanticsProperties.StateDescription])
            header.performKeyInput { pressKey(Key.Enter) }
            waitForIdle()
            assertEquals(false, expanded)
        }
    }
}
