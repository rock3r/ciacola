package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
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
import kotlin.test.Test
import kotlin.test.assertEquals

/** Arrow keys inside the inspector never nudge the selection; only the stage does (#324). */
@OptIn(ExperimentalTestApi::class)
class InspectorArrowKeysTest {

    @Test
    fun anArrowOnAnInspectorControlThatIgnoresItDoesNotMoveTheElement() = runComposeUiTest {
        val frame = FrameSpec(x = 100.0, y = 100.0, w = 200.0, h = 100.0)
        val doc = DeckDocument(
            id = "d",
            title = "d",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    nodes = listOf(NodeSpec(id = "card", frame = frame, shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("accent")))),
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        c.selectNode("card")
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 2000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        // The Layout section header is focusable and has no use for arrows.
        val header = onNodeWithTag("ciacola-doc-inspector-frame-section-header", useUnmergedTree = true)
        header.requestFocus()
        waitForIdle()
        header.performKeyInput {
            pressKey(Key.DirectionRight)
            pressKey(Key.DirectionDown)
            withKeyDown(Key.ShiftLeft) { pressKey(Key.DirectionLeft) }
        }
        waitForIdle()
        assertEquals(frame, store.document.slides.single().nodes.single().frame)
    }
}
