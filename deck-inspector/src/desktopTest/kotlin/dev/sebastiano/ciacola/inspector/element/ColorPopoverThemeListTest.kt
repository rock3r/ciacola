package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The colour popover's theme colours list is taller than its box. When it opens, the selected
 * colour must be scrolled into view, even when it sits at the end of the list.
 */
@OptIn(ExperimentalTestApi::class)
class ColorPopoverThemeListTest {

    private fun doc(color: String) = DeckDocument(
        id = "theme-list",
        title = "Theme list",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                nodes = listOf(
                    NodeSpec(
                        id = "title",
                        frame = FrameSpec(x = 100.0, y = 100.0, w = 800.0, h = 200.0),
                        text = TextPayload(value = RichTextValue.Plain("Title"), style = "body", color = color),
                    ),
                ),
            ),
        ),
    )

    private fun ComposeUiTest.openColorPopover(color: String) {
        val controller = DocumentElementInspectorController(DeckDocumentStore(doc(color), initialLoad = DeckLoadState.Loaded))
        controller.selectLocation("s1", 0)
        controller.selectNode("title")
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 1400.dp)) { DocumentElementInspectorUi(controller = controller, onCopyText = { true }) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-text-color-token-dropdown", useUnmergedTree = true).performClick()
        waitForIdle()
    }

    private fun ComposeUiTest.assertRowInsideList(token: String) {
        val list = onNodeWithTag("ciacola-doc-text-color-token-list", useUnmergedTree = true).getBoundsInRoot()
        val row = onNodeWithTag("ciacola-doc-text-color-token-$token", useUnmergedTree = true).getBoundsInRoot()
        val listRect = Rect(list.left.value, list.top.value, list.right.value, list.bottom.value)
        val rowRect = Rect(row.left.value, row.top.value, row.right.value, row.bottom.value)
        assertTrue(
            rowRect.top >= listRect.top - 0.5f && rowRect.bottom <= listRect.bottom + 0.5f,
            "The selected '$token' row ($rowRect) must be inside the visible list ($listRect)",
        )
    }

    @Test
    fun `a colour below the first screen of the list is scrolled into view`() = runComposeUiTest {
        openColorPopover("danger")
        assertRowInsideList("danger")
    }

    @Test
    fun `the last colour of the list is scrolled into view`() = runComposeUiTest {
        openColorPopover("onAccent")
        assertRowInsideList("onAccent")
    }

    @Test
    fun `a colour at the start of the list stays at the top`() = runComposeUiTest {
        openColorPopover("background")
        assertRowInsideList("background")
    }
}
