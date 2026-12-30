package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageDrawnLine
import dev.sebastiano.ciacola.inspector.StageDrawnShape
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageNodeSnapshot
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A connector fills its container with its layout box, but it is picked only on its line. The rest
 * of the slide stays empty canvas: a click there clears the selection and a drag draws a marquee.
 */
@OptIn(ExperimentalTestApi::class)
class StageConnectorPickTest {

    private fun box(id: String, x: Double, y: Double, w: Double = 200.0, h: Double = 100.0) =
        NodeSpec(id = id, frame = FrameSpec(x = x, y = y, w = w, h = h), shape = ShapePayload(geometry = ShapeGeometry.Rect))

    /** `left` and `right` with a straight line between them, from (300, 350) to (1000, 350), and `low` below. */
    private val document = DeckDocument(
        id = "d",
        title = "d",
        slides = listOf(
            SlideSpec(
                id = "s1",
                nodes = listOf(
                    box("left", 100.0, 300.0),
                    box("right", 1000.0, 300.0),
                    box("low", 100.0, 700.0),
                    NodeSpec(id = "link", connector = ConnectorPayload(from = "left", to = "right")),
                ),
            ),
        ),
    )

    /** A background with room for `left`, `right` and their line, and smaller than the slide. */
    private val panel = box("panel", 50.0, 250.0, w = 1300.0, h = 250.0)

    /** The slide of [document] with [below] under its nodes and [above] over them. */
    private fun with(below: List<NodeSpec> = emptyList(), above: List<NodeSpec> = emptyList()): DeckDocument {
        val slide = document.slides.single()
        return document.copy(slides = listOf(slide.copy(nodes = below + slide.nodes + above)))
    }

    private fun ComposeUiTest.launch(document: DeckDocument = this@StageConnectorPickTest.document): DocumentElementInspectorController {
        val controller = DocumentElementInspectorController(DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded))
        controller.selectLocation("s1", 0)
        // The renderer records a connector with the bounds of its container, here the whole stage.
        val registry = StageInspectionRegistry()
        for (node in document.slides.single().nodes) {
            val f = node.frame
            val bounds = if (f == null) {
                Rect(0f, 0f, 1920f, 1080f)
            } else {
                Rect(Offset(f.x!!.toFloat(), f.y!!.toFloat()), Size(f.w!!.toFloat(), f.h!!.toFloat()))
            }
            registry.record(
                StageNodeSnapshot(elementId = node.id, kind = "node", label = node.id, sceneIndex = 0, beatIndex = 0, stageBounds = bounds),
            )
        }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalStageInspectionRegistry provides registry) {
                    Box(
                        Modifier.size(960.dp, 540.dp).onPlaced { stage ->
                            // Stands in for the renderer: the line of `link`, in stage units.
                            val line = Path().apply { moveTo(300f, 350f); lineTo(1000f, 350f) }
                            registry.recordDrawnLine("link", owner = registry) { StageDrawnLine(listOf(StageDrawnShape(line, width = 4f)), stage, stage) }
                        },
                    ) {
                        DocumentStageDirectEditOverlay(controller = controller, stageScale = density.density * 0.5f)
                    }
                }
            }
        }
        waitForIdle()
        return controller
    }

    private fun ComposeUiTest.at(x: Float, y: Float) = Offset(x * 0.5f * density.density, y * 0.5f * density.density)

    private fun ComposeUiTest.clickStage(x: Float, y: Float) {
        val point = at(x, y)
        onNodeWithTag("ciacola-doc-stage-direct-edit").performMouseInput { click(point) }
        waitForIdle()
    }

    private fun ComposeUiTest.dragStage(from: Offset, to: Offset) {
        val start = at(from.x, from.y)
        val step = (at(to.x, to.y) - start) / 10f
        onNodeWithTag("ciacola-doc-stage-direct-edit").performMouseInput {
            moveTo(start)
            press()
            repeat(10) { moveBy(step) }
            release()
        }
        waitForIdle()
    }

    @Test
    fun `a click on empty canvas clears the selection on a slide with a connector`() = runComposeUiTest {
        val controller = launch()
        clickStage(200f, 750f)
        assertEquals(setOf("low"), controller.selectedNodeIds)

        clickStage(1500f, 900f)

        assertEquals(emptySet(), controller.selectedNodeIds)
    }

    @Test
    fun `a click on the line of a connector selects it`() = runComposeUiTest {
        val controller = launch()
        clickStage(650f, 352f)
        assertEquals(setOf("link"), controller.selectedNodeIds)
    }

    @Test
    fun `a drag of the line changes nothing in the deck`() = runComposeUiTest {
        val controller = launch()
        val before = controller.store.document

        dragStage(Offset(650f, 352f), Offset(1050f, 352f))

        assertEquals(setOf("link"), controller.selectedNodeIds)
        assertEquals(before, controller.store.document)
    }

    @Test
    fun `a drag on empty canvas draws a marquee and leaves the connector alone`() = runComposeUiTest {
        val controller = launch()
        val before = controller.store.document

        dragStage(Offset(40f, 620f), Offset(400f, 900f))

        assertEquals(setOf("low"), controller.selectedNodeIds)
        assertEquals(before, controller.store.document, "nothing moved")
    }

    @Test
    fun `a narrow area touches a thin line wherever it crosses it`() = runComposeUiTest {
        lateinit var stage: LayoutCoordinates
        setContent { Box(Modifier.size(400.dp, 300.dp).onPlaced { stage = it }) }
        waitForIdle()
        val shaft = Path().apply { moveTo(80f, 160f); lineTo(300f, 160f) }
        runOnIdle {
            val line = StageDrawnLine(listOf(StageDrawnShape(shaft, width = 1f)), stage, stage)
            for (tenth in 800..2990) {
                val x = tenth / 10f
                assertTrue(line.touches(Rect(x, 100f, x + 1f, 200f)), "at $x")
            }
            assertFalse(line.touches(Rect(101f, 100f, 102f, 159f)), "above the line")
            assertFalse(line.touches(Rect(302f, 100f, 303f, 200f)), "past its end")
        }
    }

    @Test
    fun `a marquee over the line of a connector picks it`() = runComposeUiTest {
        val controller = launch()
        dragStage(Offset(500f, 200f), Offset(800f, 500f))
        assertEquals(setOf("link"), controller.selectedNodeIds)
    }

    @Test
    fun `a click on a line that is on a background panel selects the connector`() = runComposeUiTest {
        val controller = launch(with(below = listOf(panel)))
        clickStage(650f, 352f)
        assertEquals(setOf("link"), controller.selectedNodeIds)
    }

    @Test
    fun `a drag of a line that is on a background panel leaves the panel in place`() = runComposeUiTest {
        val controller = launch(with(below = listOf(panel)))
        val before = controller.store.document

        dragStage(Offset(650f, 352f), Offset(750f, 412f))

        assertEquals(setOf("link"), controller.selectedNodeIds)
        assertEquals(before, controller.store.document)
    }

    @Test
    fun `a click next to the line selects the panel under it`() = runComposeUiTest {
        val controller = launch(with(below = listOf(panel)))
        clickStage(650f, 450f)
        assertEquals(setOf("panel"), controller.selectedNodeIds)
    }

    @Test
    fun `a click on an element at the end of the line selects that element`() = runComposeUiTest {
        val controller = launch(with(below = listOf(panel)))
        clickStage(295f, 350f)
        assertEquals(setOf("left"), controller.selectedNodeIds)
    }

    @Test
    fun `a click on a small element under the line selects that element`() = runComposeUiTest {
        val controller = launch(with(below = listOf(panel, box("label", 600.0, 320.0, w = 100.0, h = 60.0))))
        clickStage(650f, 352f)
        assertEquals(setOf("label"), controller.selectedNodeIds)
    }

    @Test
    fun `a click on a panel that covers the line selects the panel`() = runComposeUiTest {
        val controller = launch(with(above = listOf(panel)))
        clickStage(650f, 352f)
        assertEquals(setOf("panel"), controller.selectedNodeIds)
    }
}
