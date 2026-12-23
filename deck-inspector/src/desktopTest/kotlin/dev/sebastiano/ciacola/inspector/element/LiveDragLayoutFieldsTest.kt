package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** The Layout fields follow a stage drag while it happens, not only after release (#206). */
@OptIn(ExperimentalTestApi::class)
class LiveDragLayoutFieldsTest {

    private fun ComposeUiTest.field(tag: String): Double? =
        onNodeWithTag("ciacola-scrub-input-$tag", useUnmergedTree = true).fetchSemanticsNode()
            .config.getOrNull(SemanticsProperties.EditableText)?.text?.toDoubleOrNull()

    @Test
    fun `x and y show the dragged position and settle on the committed one`() = runComposeUiTest {
        val store = DeckDocumentStore(arrangeTestDocument(), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        c.selectNode("b")
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 900.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        assertEquals(400.0, field("ciacola-doc-frame-x"))

        runOnIdle {
            c.beginMultiDrag("b")
            c.updateMultiDrag(150.0, 90.0)
        }
        waitForIdle()
        assertEquals(550.0, field("ciacola-doc-frame-x"), "X follows the drag")
        assertEquals(390.0, field("ciacola-doc-frame-y"), "Y follows the drag")

        // Between half units the fields show the position the release will commit, like the readout.
        runOnIdle { c.updateMultiDrag(150.3, 89.8) }
        waitForIdle()
        assertEquals(550.5, field("ciacola-doc-frame-x"))
        assertEquals(390.0, field("ciacola-doc-frame-y"))
        runOnIdle { c.updateMultiDrag(150.0, 90.0) }
        waitForIdle()

        runOnIdle { c.commitMultiDrag(150.0, 90.0) }
        waitForIdle()
        assertEquals(550.0, field("ciacola-doc-frame-x"), "and stays on the committed position")
        assertEquals(390.0, field("ciacola-doc-frame-y"))
    }

    @Test
    fun `x and y follow a child of a scaled container by the move its frame gets`() = runComposeUiTest {
        val child = NodeSpec(id = "child", frame = FrameSpec(x = 100.0, y = 50.0, w = 100.0, h = 40.0), shape = ShapePayload(geometry = ShapeGeometry.Rect))
        val box = NodeSpec(
            id = "box",
            frame = FrameSpec(x = 200.0, y = 100.0, w = 400.0, h = 200.0),
            scale = ScaleValue.Uniform(2.0),
            stack = ContainerPayload(children = listOf(child)),
        )
        val base = arrangeTestDocument()
        val store = DeckDocumentStore(base.copy(slides = listOf(base.slides.single().copy(nodes = listOf(box)))), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        c.selectNode("child")
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 900.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        assertEquals(300.0, field("ciacola-doc-frame-x"))
        runOnIdle {
            c.beginMultiDrag("child")
            c.updateMultiDrag(100.0, 40.0)
        }
        waitForIdle()
        assertEquals(350.0, field("ciacola-doc-frame-x"), "100 on the stage is 50 in the container")
        assertEquals(170.0, field("ciacola-doc-frame-y"))
        runOnIdle { c.commitMultiDrag(100.0, 40.0) }
        waitForIdle()
        assertEquals(350.0, field("ciacola-doc-frame-x"), "and stays on the committed position")
        assertEquals(170.0, field("ciacola-doc-frame-y"))
    }
}
