package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.StudioScrollGutter
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The Layers tree and the element inspector body use the shared [StudioScrollGutter] (#220): content
 * keeps [StudioScrollGutter.ContentEnd] free at its end, and the scrollbar sits
 * [StudioScrollGutter.ScrollbarHorizontalInset] from the end edge and
 * [StudioScrollGutter.ScrollbarVerticalInset] from the top and bottom edges.
 */
@OptIn(ExperimentalTestApi::class)
class InspectorScrollGutterTest {

    @Test
    fun `the Layers tree uses the shared gutter and scrollbar inset`() {
        for (dark in listOf(true, false)) {
            runComposeUiTest {
                show(dark)
                val tree = bounds("ciacola-doc-layers-tree")
                assertScrollbarInset(tree, bounds("ciacola-doc-layers-scrollbar"), "Layers")
                val row = bounds("ciacola-doc-node-item-n0")
                // The row keeps its own 4dp end padding inside the list, as it did before the gutter.
                assertClose(tree.right - StudioScrollGutter.ContentEnd - ROW_END_PADDING, row.right, "Layers row end (dark=$dark)")
            }
        }
    }

    @Test
    fun `the element inspector body uses the shared gutter and scrollbar inset`() {
        for (dark in listOf(true, false)) {
            runComposeUiTest {
                show(dark)
                val body = bounds("ciacola-doc-element-inspector")
                assertScrollbarInset(body, bounds("ciacola-doc-element-inspector-scrollbar"), "inspector")
                val section = bounds("ciacola-doc-inspector-node-picker")
                assertClose(body.right - StudioScrollGutter.ContentEnd, section.right, "inspector section end (dark=$dark)")
            }
        }
    }

    private fun ComposeUiTest.show(dark: Boolean) {
        val store = DeckDocumentStore(bigDoc(40), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store).apply {
            selectLocation("s1", 0)
            selectNode("n0")
        }
        setKeymapContent {
            CiacolaJewelTheme(isDark = dark) {
                Box(Modifier.size(320.dp, 520.dp)) { DocumentElementInspectorUi(controller = controller) }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.bounds(tag: String): DpRect = onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot()

    private fun assertScrollbarInset(container: DpRect, bar: DpRect, what: String) {
        assertClose(container.right - StudioScrollGutter.ScrollbarHorizontalInset, bar.right, "$what scrollbar end")
        assertClose(container.top + StudioScrollGutter.ScrollbarVerticalInset, bar.top, "$what scrollbar top")
        assertClose(container.bottom - StudioScrollGutter.ScrollbarVerticalInset, bar.bottom, "$what scrollbar bottom")
    }

    private fun assertClose(expected: Dp, actual: Dp, what: String) {
        assertTrue(abs(expected.value - actual.value) <= 0.5f, "$what: expected $expected, was $actual")
    }

    private companion object {
        val ROW_END_PADDING = 4.dp
    }

    private fun bigDoc(count: Int): DeckDocument = DeckDocument(
        id = "big",
        title = "big",
        slides = listOf(
            SlideSpec(
                id = "s1",
                nodes = (0 until count).map { i ->
                    NodeSpec(
                        id = "n$i",
                        frame = FrameSpec(x = (i % 20) * 60.0, y = (i / 20) * 60.0, w = 50.0, h = 50.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#38BDF8")),
                    )
                },
            ),
        ),
    )
}
