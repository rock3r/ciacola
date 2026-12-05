package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The resize readout never covers the text of the element being resized (#191). */
class ResizeReadoutPlacementTest {

    @Test
    fun `when the text reaches below a short frame, the readout goes above it`() {
        val frame = Rect(100f, 300f, 900f, 324f)
        val renderedText = Rect(100f, 300f, 900f, 380f) // three lines past the 24-high frame
        val pill = Size(120f, 24f)
        val placement = computeDimensionPillPlacement(
            selection = frame,
            pillSize = pill,
            stageSize = Size(1920f, 1080f),
            obstacles = listOf(frame, renderedText),
            gapPx = 8f,
        )
        val pillRect = Rect(placement.x, placement.y, placement.x + pill.width, placement.y + pill.height)
        assertTrue(!pillRect.overlaps(renderedText), "readout $pillRect covers the text $renderedText")
        assertTrue(pillRect.bottom <= frame.top, "the free slot is above the frame, got $pillRect")
    }
}

/** Mid-edge handles stay off short edges, where they would pile onto the corners (#191). */
class ShortEdgeHandlesTest {

    @Test
    fun `a short wide frame drops its side handles and keeps the rest`() {
        val handles = visibleStageHandles(Rect(0f, 0f, 400f, 12f), handlePx = 8f)
        assertTrue(StageResizeHandle.E !in handles && StageResizeHandle.W !in handles, "side handles on a 12px edge: $handles")
        assertTrue(StageResizeHandle.N in handles && StageResizeHandle.S in handles)
        assertTrue(listOf(StageResizeHandle.NW, StageResizeHandle.NE, StageResizeHandle.SE, StageResizeHandle.SW).all { it in handles })
    }

    @Test
    fun `a short text box still gets its side handles`() {
        val short = Rect(0f, 0f, 400f, 12f)
        assertEquals(listOf(StageResizeHandle.E, StageResizeHandle.W), stageHandlesFor(short, handlePx = 8f, isTextBox = true))
        assertEquals(visibleStageHandles(short, handlePx = 8f), stageHandlesFor(short, handlePx = 8f, isTextBox = false))
    }

    @Test
    fun `a roomy frame keeps all eight handles`() {
        assertTrue(visibleStageHandles(Rect(0f, 0f, 400f, 200f), handlePx = 8f).size == 8)
    }
}
