package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text

/** The one section header and label column of the Design and Animate panes (#149). */
@OptIn(ExperimentalTestApi::class)
class InspectorSectionTest {

    @Test
    fun aFocusedHeaderDrawsJewelsFocusOutlineInBothThemes() {
        for (dark in listOf(true, false)) runComposeUiTest {
            var focusColor = Color.Unspecified
            setKeymapContent {
                CiacolaJewelTheme(isDark = dark) {
                    focusColor = JewelTheme.globalColors.outlines.focused
                    Column(Modifier.width(320.dp)) {
                        InspectorSection(title = "Layout", testTag = "layout") {}
                    }
                }
            }
            val header = onNodeWithTag("layout-header", useUnmergedTree = true)
            // The outline sits inside the header, so the top edge's middle pixel shows it.
            fun topEdge(): Color = header.captureToImage().toPixelMap().let { it[it.width / 2, 1] }
            assertNotEquals(focusColor, topEdge(), "no outline while unfocused (dark=$dark)")
            header.requestFocus()
            waitForIdle()
            assertEquals(focusColor, topEdge(), "focused header outline (dark=$dark)")
        }
    }

    @Test
    fun theHeaderIsTheOnlyTabStopAndEnterOrSpaceToggleIt() = runComposeUiTest {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Column(Modifier.width(320.dp)) {
                    InspectorSection(title = "Layout", testTag = "layout") {
                        Text("body", modifier = Modifier.testTag("body"))
                    }
                    InspectorSection(title = "Text", testTag = "text") {}
                }
            }
        }
        val header = onNodeWithTag("layout-header", useUnmergedTree = true)
        header.requestFocus()
        waitForIdle()
        header.assertIsFocused()

        header.performKeyInput { pressKey(Key.Spacebar) }
        waitForIdle()
        onNodeWithTag("body").assertDoesNotExist()
        header.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNodeWithTag("body").assertExists()

        // Tab skips the chevron, which does the same as the header, and lands on the next header.
        header.performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        onNodeWithTag("text-header", useUnmergedTree = true).assertIsFocused()
    }

    @Test
    fun theChevronAndTheHeaderBothCollapseAndExpandTheSection() = runComposeUiTest {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.width(320.dp)) {
                    InspectorSection(title = "Layout", testTag = "layout") {
                        Text("body", modifier = Modifier.testTag("body"))
                    }
                }
            }
        }
        onNodeWithTag("body").assertExists()
        assertEquals("Expanded", state("layout-header"))

        onNodeWithTag("layout-chevron", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("body").assertDoesNotExist()
        assertEquals("Collapsed", state("layout-header"))

        onNodeWithTag("layout-header", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("body").assertExists()
        assertEquals("Expanded", state("layout-header"))
    }

    @Test
    fun aTrailingActionRunsWithoutTogglingTheSection() = runComposeUiTest {
        var clicks = 0
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.width(320.dp)) {
                    InspectorSection(
                        title = "Timing",
                        testTag = "timing",
                        trailing = { Box(Modifier.size(width = 60.dp, height = 24.dp).clickable { clicks++ }.testTag("action")) },
                    ) {
                        Text("body", modifier = Modifier.testTag("body"))
                    }
                }
            }
        }
        val action = onNodeWithTag("action", useUnmergedTree = true)
        assertEquals(24f, action.fetchSemanticsNode().boundsInRoot.height / density.density, 0.5f, "a 24dp control in the header keeps its height")
        action.performClick()
        waitForIdle()
        assertEquals(1, clicks)
        onNodeWithTag("body").assertExists()
    }

    @Test
    fun rowsLineTheirLabelsAndControlsUpWithOrWithoutAModifiedDot() = runComposeUiTest {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Column(Modifier.width(320.dp)) {
                    // An Animate row (no dot), a Design row with a modified dot, and a number field.
                    InspectorRow(label = "X") { Box(Modifier.weight(1f).height(24.dp).testTag("a")) }
                    InspectorRow(
                        label = "A much longer label than the column",
                        leading = { ModifiedDot(modified = true, label = "B", tag = "b", onReset = {}) },
                    ) {
                        Box(Modifier.weight(1f).height(24.dp).testTag("b"))
                    }
                    InspectorNumberField(
                        label = "Delay",
                        value = 0,
                        onValueChange = { _, _ -> },
                        tag = "c",
                        modifier = Modifier.width(320.dp),
                    )
                }
            }
        }
        val a = left("a")
        assertEquals(a, left("b"), "a long label is cut, never pushes its control")
        assertEquals(a, left("ciacola-scrub-box-c"), "a number field's box starts in the same column as any row's control")
        assertEquals(
            InspectorRowDefaults.LabelInset.value * density.density,
            left("ciacola-scrub-label-c"),
            0.5f,
            "every label starts after the dot column, dot or not",
        )
    }

    private fun ComposeUiTest.state(tag: String): String? =
        onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

    private fun ComposeUiTest.left(tag: String): Float =
        onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.left
}
