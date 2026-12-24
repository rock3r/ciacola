package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeContentExtent
import dev.sebastiano.ciacola.document.NodeDrawTransform
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Vec2
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The stage chrome (outline, handles, hit testing, marquee, guides) outlines where a node draws:
 * its frame through its own `scale` about `origin`, `rotation` and `offset`, and through those of
 * its framed ancestors. Resize handles on those bounds map a drag back to the authored frame, so
 * the dragged handle stays under the pointer.
 */
class ScaledNodeChromeBoundsTest {

    private fun controller(vararg nodes: NodeSpec): DocumentElementInspectorController {
        val doc = DeckDocument(
            id = "scaled-chrome",
            title = "Scaled chrome",
            slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec()), nodes = nodes.toList())),
        )
        return DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply {
            selectLocation("s1", 0)
        }
    }

    private fun assertRectNear(expected: Rect, actual: Rect?, what: String) {
        assertNotNull(actual, "$what: missing bounds")
        val close = abs(expected.left - actual.left) <= 0.01f && abs(expected.top - actual.top) <= 0.01f &&
            abs(expected.right - actual.right) <= 0.01f && abs(expected.bottom - actual.bottom) <= 0.01f
        assertTrue(close, "$what: expected $expected but was $actual")
    }

    private val panel = NodeSpec(
        id = "panel",
        frame = FrameSpec(x = 128.0, y = 110.0, w = 1190.0, h = 500.0),
        scale = ScaleValue.Uniform(1.4),
        origin = Vec2(0.0, 0.0),
        specimen = SpecimenPayload(ref = "fixture.panel"),
    )

    @Test
    fun specimenScaledFromItsCornerIsOutlinedAtItsScaledBounds() {
        val c = controller(panel)
        assertRectNear(Rect(128f, 110f, 1318f, 610f), DocumentElementArrangeOps.nodeStageBounds(c, "panel"), "layout frame")
        assertRectNear(Rect(128f, 110f, 1794f, 810f), DocumentElementArrangeOps.nodeDrawnStageBounds(c, "panel"), "drawn bounds")
    }

    @Test
    fun textScaledAboutItsCentreIsOutlinedAtItsScaledBounds() {
        val c = controller(
            NodeSpec(
                id = "caption",
                frame = FrameSpec(x = 760.0, y = 900.0, w = 400.0, h = 80.0),
                scale = ScaleValue.Uniform(1.5),
                text = TextPayload(value = RichTextValue.Plain("Caption"), size = 48.0),
            ),
        )
        assertRectNear(Rect(660f, 880f, 1260f, 1000f), DocumentElementArrangeOps.nodeDrawnStageBounds(c, "caption"), "drawn bounds")
    }

    @Test
    fun rotatedOffsetShapeIsOutlinedByItsDrawnBoundingBox() {
        val c = controller(
            NodeSpec(
                id = "turned",
                frame = FrameSpec(x = 300.0, y = 200.0, w = 200.0, h = 100.0),
                rotation = 90.0,
                scale = ScaleValue.Uniform(1.2),
                offset = Vec2(10.0, -5.0),
                shape = ShapePayload(geometry = ShapeGeometry.Rect),
            ),
        )
        assertRectNear(Rect(350f, 125f, 470f, 365f), DocumentElementArrangeOps.nodeDrawnStageBounds(c, "turned"), "drawn bounds")
    }

    @Test
    fun childOfAScaledStackIsOutlinedThroughTheStackLayer() {
        val child = NodeSpec(
            id = "child",
            frame = FrameSpec(x = 100.0, y = 50.0, w = 100.0, h = 40.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect),
        )
        val stack = NodeSpec(
            id = "stack",
            frame = FrameSpec(x = 200.0, y = 100.0, w = 400.0, h = 200.0),
            scale = ScaleValue.Uniform(2.0),
            origin = Vec2(0.0, 0.0),
            stack = ContainerPayload(children = listOf(child)),
        )
        val c = controller(stack)
        // Child layout (300, 150)-(400, 190) in stage space; the stack doubles everything about (200, 100).
        assertRectNear(Rect(400f, 200f, 600f, 280f), DocumentElementArrangeOps.nodeDrawnStageBounds(c, "child"), "drawn bounds")
    }

    @Test
    fun autoSizedChildOfAScaledStackIsScaledOnce() {
        // No frame.w / frame.h: the size comes from the stage, which already includes the stack's 2x.
        val child = NodeSpec(
            id = "child",
            frame = FrameSpec(x = 100.0, y = 50.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect),
        )
        val stack = NodeSpec(
            id = "stack",
            frame = FrameSpec(x = 200.0, y = 100.0, w = 400.0, h = 200.0),
            scale = ScaleValue.Uniform(2.0),
            origin = Vec2(0.0, 0.0),
            stack = ContainerPayload(children = listOf(child)),
        )
        val c = controller(stack)
        // A 100 x 40 child laid out at (300, 150) draws at (400, 200), 200 x 80, through the stack.
        val measured = mapOf("child" to Rect(400f, 200f, 600f, 280f))
        val drawn = DocumentElementArrangeOps.nodeDrawnStageBounds(c, "child", stageBoundsProvider = { measured[it] })
        assertRectNear(Rect(400f, 200f, 600f, 280f), drawn, "drawn bounds")
        val layout = DocumentElementArrangeOps.nodeChromeLayoutBounds(c, "child", stageBoundsProvider = { measured[it] })
        assertRectNear(Rect(300f, 150f, 400f, 190f), layout, "layout box before the stack's layer")
    }

    @Test
    fun groupResizeScalesWhatEachNodeDrawsAndMapsItBackToItsFrame() {
        // A draws 100 to the right of its frame (offset), so it draws at x 100..200; B draws at its frame, 300..400.
        val a = NodeSpec(
            id = "a",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 100.0, h = 50.0),
            offset = Vec2(100.0, 0.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect),
        )
        val b = NodeSpec(id = "b", frame = FrameSpec(x = 300.0, y = 0.0, w = 100.0, h = 50.0), shape = ShapePayload(geometry = ShapeGeometry.Rect))
        val c = controller(a, b)
        val startRects = mapOf("a" to Rect(0f, 0f, 100f, 50f), "b" to Rect(300f, 0f, 400f, 50f))
        val startUnion = Rect(100f, 0f, 400f, 50f)
        // Double the drawn union about its left edge.
        assertTrue(c.beginGroupResizeGesture(2))
        assertTrue(c.updateGroupResizeGesture(startUnion, Rect(100f, 0f, 700f, 50f), startRects))
        c.endGroupResizeGesture(commit = true)
        val nodes = c.store.document.slides.first().nodes.associateBy { it.id }
        assertEquals(FrameSpec(x = 0.0, y = 0.0, w = 200.0, h = 50.0), nodes.getValue("a").frame, "A keeps its drawn left edge at 100")
        assertEquals(FrameSpec(x = 500.0, y = 0.0, w = 200.0, h = 50.0), nodes.getValue("b").frame, "B moves and doubles with the union")
        assertRectNear(Rect(100f, 0f, 300f, 50f), DocumentElementArrangeOps.nodeDrawnStageBounds(c, "a"), "A's drawn bounds")
    }

    @Test
    fun unscaledNodeIsOutlinedAtItsFrame() {
        val c = controller(NodeSpec(id = "plain", frame = FrameSpec(x = 10.0, y = 20.0, w = 30.0, h = 40.0), shape = ShapePayload(geometry = ShapeGeometry.Rect)))
        assertRectNear(Rect(10f, 20f, 40f, 60f), DocumentElementArrangeOps.nodeDrawnStageBounds(c, "plain"), "drawn bounds")
    }

    @Test
    fun resizeHandleDragOnAScaledNodeFollowsThePointerAndChangesTheFrameByDeltaOverScale() {
        val layout = Rect(128f, 110f, 1318f, 610f)
        val drawn = NodeDrawTransform.drawnBounds(panel, layout)
        // Drag the SE handle 140 units right and 70 down: the drawn corner follows the pointer.
        val next = computeResizedFrame(
            StageResizeHandle.SE,
            FrameSpec(x = drawn.left.toDouble(), y = drawn.top.toDouble(), w = drawn.width.toDouble(), h = drawn.height.toDouble()),
            deltaStageX = 140.0,
            deltaStageY = 70.0,
        )
        val nextDrawn = Rect(next.x!!.toFloat(), next.y!!.toFloat(), (next.x!! + next.w!!).toFloat(), (next.y!! + next.h!!).toFloat())
        val nextLayout = NodeDrawTransform.layoutForDrawn(panel, nextDrawn)
        // The authored frame grows by the drag divided by 1.4, and keeps its corner.
        assertRectNear(Rect(128f, 110f, 1418f, 660f), nextLayout, "authored frame")
        assertRectNear(nextDrawn, NodeDrawTransform.drawnBounds(panel, nextLayout), "drawn bounds after the drag")

        // About the centre, a W handle drag moves the left edge with the pointer and keeps the right edge.
        val centred = panel.copy(origin = null)
        val centredDrawn = NodeDrawTransform.drawnBounds(centred, layout)
        val pulled = Rect(centredDrawn.left - 70f, centredDrawn.top, centredDrawn.right, centredDrawn.bottom)
        val pulledLayout = NodeDrawTransform.layoutForDrawn(centred, pulled)
        assertEquals(1190f + 50f, pulledLayout.width, 0.01f, "the frame widens by 70 / 1.4")
        assertRectNear(pulled, NodeDrawTransform.drawnBounds(centred, pulledLayout), "the drawn right edge stays put")
    }

    @Test
    fun transformedCodeCardThatHugsItsCodePivotsAboutItsFullFrame() {
        val frame = Rect(60f, 80f, 860f, 200f)
        val card = Size(300f, 120f)
        for (node in listOf(
            NodeSpec(id = "rot", frame = FrameSpec(x = 60.0, y = 80.0, w = 800.0, h = 120.0), rotation = 90.0, code = CodePayload(value = "val x = 1")),
            NodeSpec(
                id = "org",
                frame = FrameSpec(x = 60.0, y = 80.0, w = 800.0, h = 120.0),
                scale = ScaleValue.Uniform(1.5),
                origin = Vec2(1.0, 1.0),
                code = CodePayload(value = "val x = 1"),
            ),
        )) {
            val c = controller(node)
            // The overlay passes the full frame and the card size: the same bounds the renderer reports.
            assertRectNear(
                NodeDrawTransform.drawnBounds(node, frame, card),
                DocumentElementArrangeOps.nodeDrawnStageBounds(c, node.id, layoutOverride = frame, content = card),
                "${node.id}: drawn bounds of the card",
            )
            assertRectNear(
                NodeDrawTransform.drawnBounds(node, frame, card),
                DocumentElementArrangeOps.nodeDrawnStageBounds(c, node.id, content = card),
                "${node.id}: drawn bounds from the document frame",
            )
        }
    }

    private fun hugCardInColumn(transform: (NodeSpec) -> NodeSpec): DocumentElementInspectorController {
        // A flow child: its bounds are measured on the stage, so they already include the column's layer.
        val card = NodeSpec(id = "card", code = CodePayload(value = "val x = 1"))
        val column = NodeSpec(
            id = "column",
            frame = FrameSpec(x = 200.0, y = 100.0, w = 800.0, h = 600.0),
            column = ContainerPayload(children = listOf(card)),
        )
        return controller(transform(column))
    }

    private fun assertHugCard(c: DocumentElementInspectorController, measured: Rect, onScreen: Rect) {
        val provider = { id: String -> if (id == "card") measured else null }
        // The card's local box is 400 x 100; its code covers 300 x 80 of it, from the top-left corner.
        val code = Size(300f, 80f)
        val layout = DocumentElementArrangeOps.nodeChromeLayoutBounds(c, "card", provider)
        assertRectNear(measured, layout, "the measured layout box")
        assertRectNear(
            onScreen,
            DocumentElementArrangeOps.contentLayoutBounds(c, "card", layout!!, code, provider),
            "the layout box clipped to the code",
        )
        assertRectNear(onScreen, DocumentElementArrangeOps.nodeDrawnStageBounds(c, "card", provider, content = code), "the drawn bounds")
    }

    @Test
    fun codeCardThatHugsItsCodeInsideAScaledColumnIsClippedInLocalSpace() {
        val c = hugCardInColumn { it.copy(scale = ScaleValue.Uniform(2.0), origin = Vec2(0.0, 0.0)) }
        // The column doubles the 400 x 100 box about (200, 100); the code's 300 x 80 becomes 600 x 160.
        assertHugCard(c, measured = Rect(200f, 100f, 1000f, 300f), onScreen = Rect(200f, 100f, 800f, 260f))
    }

    @Test
    fun codeCardThatHugsItsCodeInsideATurnedColumnIsClippedWhereItDraws() {
        val c = hugCardInColumn { it.copy(rotation = 180.0) }
        // The column turns about its centre (600, 400): the box at (200, 100)-(600, 200) draws at
        // (600, 600)-(1000, 700), and the code's left part draws on the right, at (700, 620)-(1000, 700).
        assertHugCard(c, measured = Rect(600f, 600f, 1000f, 700f), onScreen = Rect(700f, 620f, 1000f, 700f))
    }

    @Test
    fun codeCardThatHugsItsCodeInsideAScaledStackKeepsItsLocalSize() {
        // Placed from its frame: the layout box is local and the stack's layer is applied once.
        val card = NodeSpec(id = "card", frame = FrameSpec(x = 100.0, y = 50.0, w = 400.0, h = 100.0), code = CodePayload(value = "val x = 1"))
        val stack = NodeSpec(
            id = "stack",
            frame = FrameSpec(x = 200.0, y = 100.0, w = 800.0, h = 600.0),
            scale = ScaleValue.Uniform(2.0),
            origin = Vec2(0.0, 0.0),
            stack = ContainerPayload(children = listOf(card)),
        )
        val c = controller(stack)
        val code = Size(300f, 80f)
        val layout = Rect(300f, 150f, 700f, 250f)
        assertRectNear(layout, DocumentElementArrangeOps.nodeChromeLayoutBounds(c, "card"), "the local layout box")
        assertRectNear(
            Rect(300f, 150f, 600f, 230f),
            DocumentElementArrangeOps.contentLayoutBounds(c, "card", layout, code),
            "the local layout box clipped to the code",
        )
        // The code covers (300, 150)-(600, 230); the stack doubles it about (200, 100).
        assertRectNear(
            Rect(400f, 200f, 1000f, 360f),
            DocumentElementArrangeOps.nodeDrawnStageBounds(c, "card", content = code),
            "the drawn bounds of the card",
        )
    }

    /** A 100 x 40 shape at ([x], [y]) in a 200 x 100 card, the card in a row. */
    private fun cardInRow(x: Double, y: Double, cardFrame: FrameSpec, card: (NodeSpec) -> NodeSpec = { it }, row: (NodeSpec) -> NodeSpec = { it }): NodeSpec {
        val child = NodeSpec(id = "child", frame = FrameSpec(x = x, y = y, w = 100.0, h = 40.0), shape = ShapePayload(geometry = ShapeGeometry.Rect))
        val stack = NodeSpec(id = "card", frame = cardFrame, stack = ContainerPayload(children = listOf(child)))
        return row(
            NodeSpec(
                id = "row",
                frame = FrameSpec(x = 200.0, y = 100.0, w = 800.0, h = 300.0),
                origin = Vec2(0.0, 0.0),
                row = ContainerPayload(children = listOf(card(stack))),
            ),
        )
    }

    private fun drawnChild(row: NodeSpec, measuredCard: Rect): Rect? {
        val c = controller(row)
        c.stageBoundsProvider = { id -> if (id == "card") measuredCard else null }
        return DocumentElementArrangeOps.nodeDrawnStageBounds(c, "child")
    }

    @Test
    fun childOfACardInARowIgnoresThePositionTheRowIgnores() {
        // The row places the card 400 units in; the card's own x and y do nothing there.
        val row = cardInRow(20.0, 30.0, cardFrame = FrameSpec(x = 0.0, y = 0.0, w = 200.0, h = 100.0))
        assertRectNear(Rect(620f, 130f, 720f, 170f), drawnChild(row, Rect(600f, 100f, 800f, 200f)), "drawn bounds")
    }

    @Test
    fun childOfACardInAScaledOrTurnedRowIsTransformedOnce() {
        val size = FrameSpec(w = 200.0, h = 100.0)
        // The card is laid out at (300, 0) in the row. Its measured bounds already include the row's layer.
        val scaled = cardInRow(20.0, 20.0, size, row = { it.copy(scale = ScaleValue.Uniform(2.0)) })
        assertRectNear(Rect(840f, 140f, 1040f, 220f), drawnChild(scaled, Rect(800f, 100f, 1200f, 300f)), "scaled row")

        val turned = cardInRow(20.0, 10.0, size, row = { it.copy(rotation = 90.0) })
        assertRectNear(Rect(150f, 420f, 190f, 520f), drawnChild(turned, Rect(100f, 400f, 200f, 600f)), "turned row")

        // The card's own layer is not in its measured bounds: it halves the child about the card's corner.
        val both = cardInRow(
            20.0,
            20.0,
            size,
            card = { it.copy(scale = ScaleValue.Uniform(0.5), origin = Vec2(0.0, 0.0)) },
            row = { it.copy(scale = ScaleValue.Uniform(2.0)) },
        )
        assertRectNear(Rect(820f, 120f, 920f, 160f), drawnChild(both, Rect(800f, 100f, 1200f, 300f)), "scaled card in a scaled row")
    }

    @Test
    fun childOfAnAutoSizedCardInAScaledRowIsTransformedOnce() {
        // No frame at all on the card: its size comes from the stage too.
        val scaled = cardInRow(20.0, 20.0, FrameSpec(), row = { it.copy(scale = ScaleValue.Uniform(2.0)) })
        assertRectNear(Rect(840f, 140f, 1040f, 220f), drawnChild(scaled, Rect(800f, 100f, 1200f, 300f)), "drawn bounds")
    }
}
