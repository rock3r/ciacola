package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.CurvePresetCatalog
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Long curve names are never cut with no way to read them (#504). */
@OptIn(ExperimentalTestApi::class)
class CurveNamesVisibleTest {

    private val longest = CurvePresetCatalog.entries.maxBy { it.name.length }.name

    private fun SemanticsNode.textLayout(): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        return layouts.single()
    }

    @Test
    fun `the open curve menu is as wide as its longest name`() = runComposeUiTest {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.wrapContentSize()) {
                    // As narrow as the phase grid's curve column.
                    InspectorMenuComboBox(
                        labelContent = { CurveComboLabel(curveShortLabel(Curve.EaseInOut)) },
                        modifier = Modifier.width(110.dp).testTag("curve"),
                        content = { curvePresetItems(Curve.EaseInOut) {} },
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithTag("curve", useUnmergedTree = true).performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(longest, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

        val item = onAllNodesWithText(longest, useUnmergedTree = true).fetchSemanticsNodes().single()
        val layout = item.textLayout()
        assertFalse(layout.hasVisualOverflow, "\"$longest\" must not be cut in the open menu")
        assertEquals(1, layout.lineCount, "\"$longest\" must fit on one line in the open menu")
        assertTrue(
            item.size.width >= layout.multiParagraph.width.toInt(),
            "The menu item (${item.size.width}px) must be as wide as \"$longest\" (${layout.multiParagraph.width}px)",
        )
    }

    @Test
    fun `a cut curve label shows the full name in a tooltip`() = runComposeUiTest {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.width(70.dp).testTag("label")) { CurveComboLabel(longest) }
            }
        }
        waitForIdle()
        val label = onAllNodesWithText(longest, useUnmergedTree = true).fetchSemanticsNodes().single()
        assertTrue(label.textLayout().hasVisualOverflow, "The test needs a label too narrow for \"$longest\"")

        onNodeWithTag("label", useUnmergedTree = true).performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(2_000)
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(longest, useUnmergedTree = true).fetchSemanticsNodes().size == 2 }
    }

    @Test
    fun `a curve label that fits has no tooltip`() = runComposeUiTest {
        val short = curveShortLabel(Curve.EaseInOut)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.width(300.dp).testTag("label")) { CurveComboLabel(short) }
            }
        }
        waitForIdle()
        onNodeWithTag("label", useUnmergedTree = true).performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(2_000)
        waitForIdle()
        assertEquals(1, onAllNodesWithText(short, useUnmergedTree = true).fetchSemanticsNodes().size)
    }
}
