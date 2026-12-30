package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageNodeSnapshot
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonObject

/**
 * A row or a column without a width or a height takes that size from its children. A drag of a handle that
 * changes only the other size keeps it so: the card still grows and shrinks with what is in it.
 */
@OptIn(ExperimentalTestApi::class)
class HuggingContainerResizeTest {

    private val content = ContainerPayload(
        children = listOf(NodeSpec(id = "child", frame = FrameSpec(w = 120.0, h = 150.0), shape = ShapePayload(geometry = ShapeGeometry.Rect))),
    )

    private fun column(frame: FrameSpec) = NodeSpec(id = "card", frame = frame, column = content)

    private fun row(frame: FrameSpec) = NodeSpec(id = "card", frame = frame, row = content)

    private fun controller(card: NodeSpec, beat: Int = 0): DocumentElementInspectorController {
        val slide = SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(card))
        val store = DeckDocumentStore(DeckDocument(id = "hugging", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        return DocumentElementInspectorController(store).apply {
            selectLocation("s1", beat)
            selectNode("card")
        }
    }

    private val DocumentElementInspectorController.card: NodeSpec get() = store.document.slides.single().nodes.single()

    /** Mounts the stage at half a dp per stage unit, where the renderer measured the card at 200 × 150. */
    private fun ComposeUiTest.mount(c: DocumentElementInspectorController) {
        val registry = StageInspectionRegistry()
        val bounds = Rect(200f, 100f, 400f, 250f)
        registry.record(StageNodeSnapshot(elementId = "card", kind = "Column", label = "card", sceneIndex = 0, beatIndex = 0, stageBounds = bounds))
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalStageInspectionRegistry provides registry) {
                    Box(Modifier.size(960.dp, 540.dp)) {
                        DocumentStageDirectEditOverlay(controller = c, stageScale = density.density * 0.5f)
                    }
                }
            }
        }
        waitForIdle()
    }

    /** Drags [handle] by ([dx], [dy]) stage units and lets it go. */
    private fun ComposeUiTest.drag(handle: String, dx: Float, dy: Float) {
        val step = Offset(dx, dy) * (density.density * 0.5f / 10f)
        onNodeWithTag("ciacola-stage-resize-handle-card-$handle", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            repeat(10) { moveBy(step) }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-stage-direct-edit").performMouseInput { release() }
        waitForIdle()
    }

    @Test
    fun `a wider column still takes its height from its children`() = runComposeUiTest {
        val c = controller(column(FrameSpec(x = 200.0, y = 100.0, w = 200.0)))
        mount(c)
        drag("E", 60f, 0f)
        assertEquals(FrameSpec(x = 200.0, y = 100.0, w = 260.0), c.card.frame)
    }

    @Test
    fun `a taller row still takes its width from its children`() = runComposeUiTest {
        val c = controller(row(FrameSpec(x = 200.0, y = 100.0, h = 150.0)))
        mount(c)
        drag("S", 0f, 60f)
        assertEquals(FrameSpec(x = 200.0, y = 100.0, h = 210.0), c.card.frame)
    }

    @Test
    fun `a later build sets only the width that the drag changes`() = runComposeUiTest {
        val base = FrameSpec(x = 200.0, y = 100.0, w = 200.0)
        val c = controller(column(base), beat = 1)
        c.editAllBuilds = false
        mount(c)
        drag("E", 60f, 0f)
        assertEquals(base, c.card.frame)
        val keys = c.card.builds.filterIsInstance<Build.Change>().flatMap { (it.set["frame"] as? JsonObject)?.keys.orEmpty() }
        assertEquals(listOf("w"), keys)
    }

    @Test
    fun `a drag that changes the height gives the column that height`() = runComposeUiTest {
        val c = controller(column(FrameSpec(x = 200.0, y = 100.0, w = 200.0)))
        mount(c)
        drag("SE", 60f, 40f)
        assertEquals(FrameSpec(x = 200.0, y = 100.0, w = 260.0, h = 190.0), c.card.frame)
    }

    @Test
    fun `a column with its own height keeps it`() = runComposeUiTest {
        val c = controller(column(FrameSpec(x = 200.0, y = 100.0, w = 200.0, h = 150.0)))
        mount(c)
        drag("E", 60f, 0f)
        assertEquals(FrameSpec(x = 200.0, y = 100.0, w = 260.0, h = 150.0), c.card.frame)
    }
}
