package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageNodeSnapshot
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Align and Distribute use the part of a code card that shows, as its outline does, and not its wider frame. */
@OptIn(ExperimentalTestApi::class)
class AlignCodeCardTest {

    /** Each card has an 800 x 200 frame, and its code covers 300 x 100 of it. */
    private val shown = Size(300f, 100f)

    private fun card(x: Double, y: Double, id: String = "card") =
        NodeSpec(id = id, frame = FrameSpec(x = x, y = y, w = 800.0, h = 200.0), code = CodePayload(value = "val x = 1"))

    private fun box(id: String, x: Double, y: Double, w: Double = 100.0) =
        NodeSpec(id = id, frame = FrameSpec(x = x, y = y, w = w, h = 50.0), shape = ShapePayload(geometry = ShapeGeometry.Rect))

    /** Shows the stage overlay for [nodes], all selected, with the code cards as the renderer reports them. */
    private fun ComposeUiTest.stage(vararg nodes: NodeSpec): DocumentElementInspectorController {
        val slide = SlideSpec(id = "s1", beats = listOf(BeatSpec()), nodes = nodes.toList())
        val c = DocumentElementInspectorController(DeckDocumentStore(DeckDocument(id = "cards", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded))
        c.selectLocation("s1", 0)
        c.selectNodes(nodes.map { it.id }.toSet(), primaryId = nodes.first().id)
        val registry = StageInspectionRegistry()
        for (node in nodes) {
            val frame = node.frame!!
            val bounds = Rect(frame.x!!.toFloat(), frame.y!!.toFloat(), (frame.x!! + frame.w!!).toFloat(), (frame.y!! + frame.h!!).toFloat())
            registry.record(
                StageNodeSnapshot(elementId = node.id, kind = "node", label = node.id, sceneIndex = 0, beatIndex = 0, stageBounds = bounds),
                contentSizeProvider = if (node.code != null) ({ shown }) else null,
            )
        }
        setContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalStageInspectionRegistry provides registry) {
                    Box(Modifier.size(960.dp, 540.dp)) {
                        DocumentStageDirectEditOverlay(controller = c, stageScale = density.density * 0.5f)
                    }
                }
            }
        }
        waitForIdle()
        return c
    }

    private fun DocumentElementInspectorController.outline(id: String): Rect {
        val content = if (id.startsWith("card")) shown else null
        return assertNotNull(DocumentElementArrangeOps.nodeDrawnStageBounds(this, id, content = content))
    }

    private fun DocumentElementInspectorController.x(id: String) = store.document.slides.single().nodes.single { it.id == id }.frame?.x

    @Test
    fun `align right lines up the right edge of the code`() = runComposeUiTest {
        val c = stage(card(100.0, 100.0), box("box", 1_000.0, 500.0))
        runOnIdle { assertTrue(c.alignSelectedNodes(NodeAlignment.Right)) }
        assertEquals(1_100f, c.outline("card").right, 0.5f)
        assertEquals(1_000.0, c.x("box"), "the edge of the selection does not move")
    }

    @Test
    fun `align centre lines up the centre of the code`() = runComposeUiTest {
        val c = stage(card(100.0, 100.0), box("box", 1_000.0, 500.0))
        runOnIdle { assertTrue(c.alignSelectedNodes(NodeAlignment.CenterH)) }
        assertEquals(600f, c.outline("card").center.x, 0.5f, "the centre of 100 to 1100")
        assertEquals(600f, c.outline("box").center.x, 0.5f)
    }

    @Test
    fun `distribute gives equal gaps next to the code`() = runComposeUiTest {
        val c = stage(card(100.0, 100.0), box("middle", 700.0, 400.0), box("last", 1_500.0, 700.0))
        runOnIdle { assertTrue(c.distributeSelectedNodes(DistributeAxis.Horizontal)) }
        val before = c.outline("middle").left - c.outline("card").right
        val after = c.outline("last").left - c.outline("middle").right
        assertEquals(before, after, 1f)
        assertEquals(500f, after, 1f)
    }

    @Test
    fun `one card lines up with the slide by its code`() = runComposeUiTest {
        val c = stage(card(100.0, 100.0))
        val stage = c.store.document.stage
        runOnIdle { assertTrue(c.alignSelectedNodes(NodeAlignment.Right)) }
        assertEquals(stage.width.toFloat(), c.outline("card").right, 0.5f)
        runOnIdle { assertTrue(c.alignSelectedNodes(NodeAlignment.Bottom)) }
        assertEquals(stage.height.toFloat(), c.outline("card").bottom, 0.5f)
    }

    @Test
    fun `a scaled and a turned card line up by the code they draw`() = runComposeUiTest {
        val c = stage(
            card(100.0, 100.0, "card-scaled").copy(scale = ScaleValue.Uniform(1.5), origin = Vec2(0.0, 0.0)),
            card(300.0, 500.0, "card-turned").copy(rotation = 90.0),
            box("box", 1_400.0, 900.0),
        )
        runOnIdle { assertTrue(c.alignSelectedNodes(NodeAlignment.Right)) }
        for (id in listOf("card-scaled", "card-turned", "box")) assertEquals(1_500f, c.outline(id).right, 0.5f, id)
    }

    @Test
    fun `an element that fills its frame lines up as before`() = runComposeUiTest {
        val c = stage(box("a", 100.0, 100.0, w = 400.0), box("b", 1_000.0, 500.0))
        runOnIdle { assertTrue(c.alignSelectedNodes(NodeAlignment.Right)) }
        assertEquals(700.0, c.x("a"))
    }
}
