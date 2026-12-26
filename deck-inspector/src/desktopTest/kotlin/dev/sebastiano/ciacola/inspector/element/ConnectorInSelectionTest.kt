package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageNodeSnapshot
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A connector fills its container, so it does not count for the frame of a selection, and it follows its ends. */
@OptIn(ExperimentalTestApi::class)
class ConnectorInSelectionTest {

    private fun shape(id: String, x: Double, y: Double) =
        NodeSpec(id = id, frame = FrameSpec(x, y, 200.0, 100.0), shape = ShapePayload(geometry = ShapeGeometry.Rect))

    private val link = NodeSpec(id = "link", connector = ConnectorPayload(from = "a", to = "b"))

    private val glow = NodeSpec(id = "glow", mark = MarkPayload(anchor = "a"))

    private fun ComposeUiTest.mount(vararg selected: String): DocumentElementInspectorController {
        val doc = DeckDocument(
            id = "connector-selection",
            title = "Connector selection",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s1", nodes = listOf(shape("a", 400.0, 300.0), shape("b", 800.0, 500.0), link, glow))),
        )
        val c = DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
        c.selectLocation("s1", 0)
        c.selectNodes(linkedSetOf(*selected), primaryId = selected.first())
        val registry = StageInspectionRegistry()
        for ((id, bounds) in mapOf(
            "a" to Rect(400f, 300f, 600f, 400f),
            "b" to Rect(800f, 500f, 1000f, 600f),
            "link" to Rect(0f, 0f, 1920f, 1080f),
            "glow" to Rect(410f, 310f, 460f, 330f),
        )) {
            registry.record(StageNodeSnapshot(elementId = id, kind = "Shape", label = id, sceneIndex = 0, beatIndex = 0, stageBounds = bounds))
        }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalStageInspectionRegistry provides registry) {
                    Box(Modifier.size(960.dp, 540.dp)) { DocumentStageDirectEditOverlay(controller = c, stageScale = density.density * 0.5f) }
                }
            }
        }
        waitForIdle()
        return c
    }

    private fun DocumentElementInspectorController.node(id: String) = store.document.slides.single().nodes.single { it.id == id }

    private fun ComposeUiTest.assertSelectionFrame(expected: Rect) {
        val scale = density.density * 0.5f
        val px = onNodeWithTag("ciacola-doc-stage-multi-selection-bounds", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val off = listOf(px.left / scale - expected.left, px.top / scale - expected.top, px.right / scale - expected.right, px.bottom / scale - expected.bottom)
        assertTrue(off.all { abs(it) <= 2f }, "expected $expected but it is off by $off")
    }

    private val southEast = "ciacola-stage-resize-handle-$MULTI_SELECTION_HANDLE_KEY-SE"

    private fun ComposeUiTest.assertHandles(id: String, shown: Boolean) {
        for (handle in listOf("NW", "N", "NE", "E", "SE", "S", "SW", "W")) {
            val node = onNodeWithTag("ciacola-stage-resize-handle-$id-$handle", useUnmergedTree = true)
            if (shown) node.assertExists() else node.assertDoesNotExist()
        }
    }

    private fun ComposeUiTest.pullCorner(dx: Float, dy: Float) {
        val step = Offset(dx, dy) * (density.density * 0.5f / 10f)
        onNodeWithTag(southEast, useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            repeat(10) { moveBy(step) }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-stage-direct-edit").performMouseInput { release() }
        waitForIdle()
    }

    @Test
    fun `the frame goes around the shapes, and a resize leaves the connector to its ends`() = runComposeUiTest {
        val c = mount("a", "b", "link")
        assertSelectionFrame(Rect(400f, 300f, 1000f, 600f))
        pullCorner(300f, 150f)
        assertTrue(c.node("a").frame!!.w!! > 250.0, "the shapes are resized: ${c.node("a").frame}")
        assertEquals(link, c.node("link"))
    }

    @Test
    fun `a turn of the selection does not turn the connector`() = runComposeUiTest {
        val c = mount("a", "b", "link")
        val overlay = onNodeWithTag("ciacola-doc-stage-direct-edit")
        overlay.performKeyInput { keyDown(PrimaryModifierKey) }
        pullCorner(-200f, 300f)
        overlay.performKeyInput { keyUp(PrimaryModifierKey) }
        assertTrue(c.node("a").rotation > 5.0, "the shapes turn: ${c.node("a").rotation}")
        assertEquals(link, c.node("link"))
    }

    @Test
    fun `one shape and its connector have the frame of the shape and no handles`() = runComposeUiTest {
        mount("a", "link")
        assertSelectionFrame(Rect(400f, 300f, 600f, 400f))
        onNodeWithTag(southEast, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `a connector or a mark alone has no resize handles`() = runComposeUiTest {
        val c = mount("link")
        assertHandles("link", shown = false)
        runOnIdle { c.selectNode("glow") }
        waitForIdle()
        assertHandles("glow", shown = false)
        runOnIdle { c.selectNode("a") }
        waitForIdle()
        assertHandles("a", shown = true)
    }

    @Test
    fun `the readout of a move shows the position of the shapes`() = runComposeUiTest {
        mount("a", "b", "link")
        val scale = density.density * 0.5f
        onNodeWithTag("ciacola-doc-stage-direct-edit").performMouseInput {
            moveTo(Offset(500f, 350f) * scale)
            press()
            repeat(10) { moveBy(Offset(7f, 0f) * scale) }
        }
        waitForIdle()
        onNode(hasText("X 4", substring = true), useUnmergedTree = true).assertExists()
    }
}
