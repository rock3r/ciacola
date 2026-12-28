package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextVerticalAligns
import dev.sebastiano.ciacola.document.render.DocumentTextHeightMeasurer
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalPendingTextEdits
import dev.sebastiano.ciacola.ui.PendingTextEdits
import kotlin.test.Test
import kotlin.test.assertEquals

/** The Align buttons and the text layout switch take no focus, so a typed position is still unsaved when they are clicked. */
@OptIn(ExperimentalTestApi::class)
class TypedPositionThenAlignTest {
    @Test
    fun `Align left wins over a position that was typed and not saved yet`() = runComposeUiTest {
        val node = NodeSpec(
            id = "a",
            frame = FrameSpec(x = 100.0, y = 100.0, w = 200.0, h = 100.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect),
        )
        val store = DeckDocumentStore(
            DeckDocument(id = "align", slides = listOf(SlideSpec(id = "s1", nodes = listOf(node)))),
            initialLoad = DeckLoadState.Loaded,
        )
        fun x() = store.document.slides.single().nodes.single().frame?.x
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 0)
        controller.selectNode("a")
        setKeymapContent {
            CompositionLocalProvider(LocalPendingTextEdits provides PendingTextEdits()) {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = controller, onCopyText = { true }) }
                }
            }
        }
        waitForIdle()
        val field = onNodeWithTag("ciacola-scrub-input-ciacola-doc-frame-x", useUnmergedTree = true)
        field.performClick()
        waitForIdle()
        field.performTextReplacement("500")
        waitForIdle()
        assertEquals(100.0, x(), "nothing is saved while typing")

        onNodeWithTag("ciacola-doc-align-left", useUnmergedTree = true).performClick()
        waitForIdle()

        assertEquals(0.0, x(), "the element is at the left edge")
        runOnIdle { store.undo() }
        assertEquals(500.0, x(), "the typed position is its own undo step")
        runOnIdle { store.undo() }
        assertEquals(100.0, x())
    }

    @Test
    fun `Text box keeps the text in place below a Y that was typed and not saved yet`() = runDesktopComposeUiTest(width = 400, height = 3000) {
        // The window is tall, because a real click does not reach a row below it.
        val node = NodeSpec(
            id = "a",
            frame = FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 200.0),
            text = TextPayload(RichTextValue.Plain("Hello"), layout = TextLayouts.AREA, verticalAlign = TextVerticalAligns.BOTTOM),
        )
        val store = DeckDocumentStore(
            DeckDocument(id = "layout", slides = listOf(SlideSpec(id = "s1", nodes = listOf(node)))),
            initialLoad = DeckLoadState.Loaded,
        )
        fun y() = store.document.slides.single().nodes.single().frame?.y
        val controller = DocumentElementInspectorController(store)
        controller.textHeightMeasurer = DocumentTextHeightMeasurer { _, _ -> 50.0 }
        controller.selectLocation("s1", 0)
        controller.selectNode("a")
        setKeymapContent {
            CompositionLocalProvider(LocalPendingTextEdits provides PendingTextEdits()) {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = controller, onCopyText = { true }) }
                }
            }
        }
        waitForIdle()
        val field = onNodeWithTag("ciacola-scrub-input-ciacola-doc-frame-y", useUnmergedTree = true)
        field.performClick()
        waitForIdle()
        field.performTextReplacement("300")
        waitForIdle()
        assertEquals(100.0, y(), "nothing is saved while typing")

        onNodeWithTag("ciacola-doc-text-layout-box", useUnmergedTree = true).performClick()
        waitForIdle()

        // The area went to 300, and its 50 high text sat at the bottom of 200.
        assertEquals(450.0, y(), "the box is where the text was")
    }
}
