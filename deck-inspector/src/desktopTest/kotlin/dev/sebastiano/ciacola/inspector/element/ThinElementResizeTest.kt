package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Making a divider or a horizontal line longer from a corner handle keeps it as thin as it was. A
 * line in a frame taller than 4 units draws as a diagonal, so a drag that made the frame taller
 * also tilted the line.
 */
@OptIn(ExperimentalTestApi::class)
class ThinElementResizeTest {

    private val thin = FrameSpec(x = 400.0, y = 200.0, w = 400.0, h = 4.0)

    /** Drags the bottom-right handle of a 400 × 4 line by [stageDelta] stage units and returns its frame. */
    private fun ComposeUiTest.dragCorner(rotation: Double, stageDelta: Offset): FrameSpec {
        val line = NodeSpec(
            id = "line",
            frame = thin,
            rotation = rotation,
            shape = ShapePayload(geometry = ShapeGeometry.Line, stroke = StrokeSpec(color = "#FFFFFF", width = 2.0)),
        )
        val doc = DeckDocument(
            id = "thin-resize",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s1", nodes = listOf(line))),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store).apply {
            selectLocation("s1", 0)
            selectNode("line")
        }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) {
                    DocumentStageDirectEditOverlay(controller = c, stageScale = density.density * 0.5f)
                }
            }
        }
        waitForIdle()
        val step = stageDelta * (density.density * 0.5f / 10f)
        onNodeWithTag("ciacola-stage-resize-handle-line-SE", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            repeat(10) { moveBy(step) }
            release()
        }
        waitForIdle()
        return assertNotNull(store.document.slides.single().nodes.single().frame)
    }

    @Test
    fun `dragging a corner of a line sideways only makes it longer`() = runComposeUiTest {
        val frame = dragCorner(rotation = 0.0, stageDelta = Offset(120f, 0f))
        assertEquals(4.0, frame.h, "the line stays thin, so it stays horizontal")
        assertEquals(200.0, frame.y)
        assertTrue(assertNotNull(frame.w) > 500.0, "and it is longer: ${frame.w}")
    }

    @Test
    fun `a turned line stays thin too`() = runComposeUiTest {
        // Along the line, which is turned by 30 degrees.
        val frame = dragCorner(rotation = 30.0, stageDelta = Offset(103.9f, 60f))
        assertEquals(4.0, frame.h)
        assertTrue(assertNotNull(frame.w) > 500.0, "and it is longer: ${frame.w}")
    }

    @Test
    fun `a thin side changes once the drag takes it past the least size`() {
        val sideways = computeResizedFrame(StageResizeHandle.SE, thin, 100.0, 3.0)
        assertEquals(thin.copy(w = 500.0), sideways)
        val taller = computeResizedFrame(StageResizeHandle.SE, thin, 0.0, 40.0)
        assertEquals(thin.copy(h = 44.0), taller)
        val upwards = computeResizedFrame(StageResizeHandle.NE, thin, 0.0, -40.0)
        assertEquals(thin.copy(y = 160.0, h = 44.0), upwards, "the bottom edge stays put")
    }

    @Test
    fun `resizing a selection keeps a divider thin`() {
        val union = Rect(0f, 0f, 400f, 200f)
        val frames = DocumentElementArrangeOps.groupResizeFrames(
            startUnion = union,
            nextUnion = Rect(0f, 0f, 800f, 200f),
            startRects = mapOf("divider" to Rect(0f, 0f, 400f, 4f), "card" to Rect(0f, 100f, 400f, 200f)),
        )
        assertEquals(FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 4.0), frames["divider"])
        assertEquals(FrameSpec(x = 0.0, y = 100.0, w = 800.0, h = 100.0), frames["card"])
    }
}
