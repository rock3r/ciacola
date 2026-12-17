package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A leaf row's icon lines up with a group row's icon at the same depth, and a group's expand toggle
 * is a 24dp-wide hit target as tall as the row, without making the row taller.
 */
@OptIn(ExperimentalTestApi::class)
class LayersTreeRowAlignmentTest {

    private val frame = FrameSpec(x = 0.0, y = 0.0, w = 100.0, h = 40.0)

    private fun text(id: String) = NodeSpec(id = id, frame = frame, text = TextPayload(value = RichTextValue.Plain(id)))

    @Test
    fun leafAndGroupRowsLineUpAndTheToggleIsEasyToHit() = runComposeUiTest {
        val nodes = listOf(
            text("leaf"),
            NodeSpec(id = "group", frame = frame, stack = ContainerPayload(children = listOf(text("child")))),
        )
        val doc = DeckDocument(id = "d", title = "d", slides = listOf(SlideSpec(id = "s1", nodes = nodes)))
        val controller = DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
            .apply { selectLocation("s1", 0) }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(320.dp, 400.dp)) { DocumentLayersTree(controller = controller) }
            }
        }
        waitForIdle()
        fun bounds(tag: String) = onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot()

        assertEquals(bounds("ciacola-doc-node-icon-group").left, bounds("ciacola-doc-node-icon-leaf").left, "leaf and group icons line up")
        val toggle = bounds("ciacola-doc-node-toggle-group")
        val item = bounds("ciacola-doc-node-item-group")
        assertEquals(LAYER_TOGGLE_WIDTH_DP.dp, toggle.right - toggle.left, "the toggle is 24dp wide")
        assertEquals(item.bottom - item.top, toggle.bottom - toggle.top, "the toggle is as tall as the row")
        assertTrue(item.bottom - item.top <= 22.dp, "the row keeps its 22dp height: ${item.bottom - item.top}")
    }
}
