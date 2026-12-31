package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Rect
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject

/**
 * A row or a column without a width or a height takes that size from its children. It still does after a
 * resize of several elements that changes only the other size, as after a resize of the card alone.
 */
class GroupResizeHuggedSizesTest {

    private val content = ContainerPayload(
        children = listOf(NodeSpec(id = "child", frame = FrameSpec(w = 120.0, h = 100.0), shape = ShapePayload(geometry = ShapeGeometry.Rect))),
    )

    private val shape = NodeSpec(
        id = "shape",
        frame = FrameSpec(x = 500.0, y = 100.0, w = 100.0, h = 100.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
    )

    private fun column(frame: FrameSpec) = NodeSpec(id = "card", frame = frame, column = content)

    private fun row(frame: FrameSpec) = NodeSpec(id = "card", frame = frame, row = content)

    /** Where the stage measured the column: its height is not a whole number of half units. */
    private val columnBounds = Rect(200f, 100f, 400f, 223.3f)

    /** Where the stage measured the row: its width is not a whole number of half units. */
    private val rowBounds = Rect(200f, 100f, 323.3f, 250f)

    /** Resizes [card], drawn at [bounds], together with [shape], to [sx] by [sy] times their common frame. */
    private fun resized(card: NodeSpec, bounds: Rect, sx: Float, sy: Float, beat: Int = 0, allBuilds: Boolean = false): Map<String, NodeSpec> {
        val slide = SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(card, shape))
        val store = DeckDocumentStore(DeckDocument(id = "group-hugging", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", beat)
        controller.selectNodes(setOf("card", "shape"), primaryId = "card")
        controller.editAllBuilds = allBuilds

        val union = Rect(200f, 100f, 600f, bounds.bottom)
        val next = Rect(union.left, union.top, union.left + union.width * sx, union.top + union.height * sy)
        assertTrue(controller.beginGroupResizeGesture(2))
        assertTrue(controller.updateGroupResizeGesture(union, next, mapOf("card" to bounds, "shape" to Rect(500f, 100f, 600f, 200f))))
        controller.endGroupResizeGesture(commit = true)
        return store.document.slides.single().nodes.associateBy { it.id }
    }

    @Test
    fun `a wider column still takes its height from its children`() {
        val nodes = resized(column(FrameSpec(x = 200.0, y = 100.0, w = 200.0)), columnBounds, sx = 2f, sy = 1f)
        assertEquals(FrameSpec(x = 200.0, y = 100.0, w = 400.0), nodes.getValue("card").frame)
        assertEquals(FrameSpec(x = 800.0, y = 100.0, w = 200.0, h = 100.0), nodes.getValue("shape").frame)
    }

    @Test
    fun `a taller row still takes its width from its children`() {
        val nodes = resized(row(FrameSpec(x = 200.0, y = 100.0, h = 150.0)), rowBounds, sx = 1f, sy = 2f)
        assertEquals(FrameSpec(x = 200.0, y = 100.0, h = 300.0), nodes.getValue("card").frame)
        assertEquals(FrameSpec(x = 500.0, y = 100.0, w = 100.0, h = 200.0), nodes.getValue("shape").frame)
    }

    @Test
    fun `a later build sets only the width that the resize changes`() {
        val base = FrameSpec(x = 200.0, y = 100.0, w = 200.0)
        val card = resized(column(base), columnBounds, sx = 2f, sy = 1f, beat = 1).getValue("card")
        assertEquals(base, card.frame)
        val keys = card.builds.filterIsInstance<Build.Change>().flatMap { (it.set["frame"] as? JsonObject)?.keys.orEmpty() }
        assertEquals(listOf("w"), keys)
    }

    @Test
    fun `a resize on all builds keeps the height of a column automatic`() {
        val nodes = resized(column(FrameSpec(x = 200.0, y = 100.0, w = 200.0)), columnBounds, sx = 2f, sy = 1f, beat = 1, allBuilds = true)
        assertEquals(FrameSpec(x = 200.0, y = 100.0, w = 400.0), nodes.getValue("card").frame)
    }

    @Test
    fun `a resize on all builds keeps the width of a row automatic`() {
        val nodes = resized(row(FrameSpec(x = 200.0, y = 100.0, h = 150.0)), rowBounds, sx = 1f, sy = 2f, beat = 1, allBuilds = true)
        assertEquals(FrameSpec(x = 200.0, y = 100.0, h = 300.0), nodes.getValue("card").frame)
    }

    @Test
    fun `a resize that changes the height gives the column that height`() {
        val nodes = resized(column(FrameSpec(x = 200.0, y = 100.0, w = 200.0)), columnBounds, sx = 2f, sy = 2f)
        assertEquals(FrameSpec(x = 200.0, y = 100.0, w = 400.0, h = 246.5), nodes.getValue("card").frame)
    }

    @Test
    fun `a column with its own height keeps it`() {
        val bounds = Rect(200f, 100f, 400f, 250f)
        val nodes = resized(column(FrameSpec(x = 200.0, y = 100.0, w = 200.0, h = 150.0)), bounds, sx = 2f, sy = 1f)
        assertEquals(FrameSpec(x = 200.0, y = 100.0, w = 400.0, h = 150.0), nodes.getValue("card").frame)
    }
}
