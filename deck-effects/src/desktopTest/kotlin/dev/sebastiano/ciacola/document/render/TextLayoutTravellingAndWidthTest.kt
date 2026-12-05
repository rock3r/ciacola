package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextVerticalAligns
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Text boxes and text areas keep their layout rules during a Magic Move, and a text box without a
 * width stays on one line whatever width its parent has.
 */
class TextLayoutTravellingAndWidthTest {

    private fun RenderedFrame.inkRows(channel: Int, threshold: Int = 128): IntRange? {
        var first = -1
        var last = -1
        for (y in 0 until height) {
            if ((0 until width).any { x -> pixelRgba(x, y)[channel] > threshold }) {
                if (first < 0) first = y
                last = y
            }
        }
        return if (first < 0) null else first..last
    }

    /** Rows with pure blue surface pixels, leaving out the white text drawn over it. */
    private fun RenderedFrame.blueSurfaceRows(): IntRange? {
        var first = -1
        var last = -1
        for (y in 0 until height) {
            if ((0 until width).any { x -> pixelRgba(x, y).let { it[2] > 128 && it[0] < 64 } }) {
                if (first < 0) first = y
                last = y
            }
        }
        return if (first < 0) null else first..last
    }

    private fun text(value: String, layout: String? = null, verticalAlign: String? = null, surface: SurfaceSpec? = null) =
        TextPayload(
            RichTextValue.Plain(value),
            size = TEXT_SIZE,
            color = "#FFFFFF",
            layout = layout,
            verticalAlign = verticalAlign,
            surface = surface,
        )

    private fun slide(id: String, nodes: List<NodeSpec>, magicMove: Boolean = false) = SlideSpec(
        id = id,
        background = Fill.Solid("#000000"),
        nodes = nodes,
        transition = if (magicMove) TransitionSpec(type = TransitionType.MagicMove, durationMs = 400, curve = Curve.Linear) else null,
    )

    /** Renders the Magic Move from a slide with [fromX] to one with [toX], half way through. */
    private fun midMagicMove(node: (x: Double) -> NodeSpec): RenderedFrame = magicMoveAt(0.5f) { x, _ -> node(x) }

    /** Renders the Magic Move from slide `a` to slide `b` at [progress]; [node] gets the slide's x and index. */
    private fun magicMoveAt(progress: Float, node: (x: Double, slide: Int) -> NodeSpec): RenderedFrame {
        val doc = DeckDocument(
            id = "text-layout-travelling",
            stage = compactStage(STAGE_W, STAGE_H),
            slides = listOf(slide("a", listOf(node(0.0, 0)), magicMove = true), slide("b", listOf(node(80.0, 1)))),
        )
        return DocumentStageHarness(doc).use { h ->
            h.settle(4)
            h.seekSegment(h.crossFromStateIndex(0), progress)
        }
    }

    /** A text area that is bottom aligned on the first slide and top aligned on the second. */
    private fun bottomToTop(x: Double, slide: Int) = NodeSpec(
        id = "t",
        frame = FrameSpec(x = x, y = 0.0, w = 300.0, h = FRAME_H),
        text = text("Ow", verticalAlign = if (slide == 0) TextVerticalAligns.BOTTOM else null),
    )

    private fun inMovingGroup(child: NodeSpec, x: Double) = NodeSpec(
        id = "group",
        frame = FrameSpec(x = x, y = 0.0, w = 300.0, h = FRAME_H),
        stack = ContainerPayload(children = listOf(child.copy(frame = child.frame?.copy(x = 0.0)))),
    )

    private fun renderStill(nodes: List<NodeSpec>): RenderedFrame =
        DocumentStageHarness(
            DeckDocument(id = "text-layout-width", stage = compactStage(STAGE_W, STAGE_H), slides = listOf(slide("a", nodes))),
        ).use { it.settle(4) }

    @Test
    fun `a bottom aligned text area stays at the bottom of its frame during a magic move`() {
        val rows = midMagicMove { x ->
            NodeSpec(id = "t", frame = FrameSpec(x = x, y = 0.0, w = 300.0, h = FRAME_H), text = text("Ow", verticalAlign = TextVerticalAligns.BOTTOM))
        }.inkRows(0)!!
        assertTrue(rows.last in (FRAME_H.toInt() - 40) until FRAME_H.toInt(), "the text ends near the frame bottom, was $rows")
    }

    @Test
    fun `a middle aligned text area inside a moving container stays centred during a magic move`() {
        val rows = midMagicMove { x ->
            NodeSpec(
                id = "group",
                frame = FrameSpec(x = x, y = 0.0, w = 300.0, h = FRAME_H),
                stack = ContainerPayload(
                    children = listOf(
                        NodeSpec(
                            id = "t",
                            frame = FrameSpec(x = 0.0, y = 0.0, w = 300.0, h = FRAME_H),
                            text = text("Ow", verticalAlign = TextVerticalAligns.MIDDLE),
                        ),
                    ),
                ),
            )
        }.inkRows(0)!!
        val centre = (rows.first + rows.last) / 2
        assertTrue(centre in (FRAME_H.toInt() / 2 - 12)..(FRAME_H.toInt() / 2 + 12), "the text is centred, was $rows")
    }

    @Test
    fun `a text box inside a moving container keeps hugging its text during a magic move`() {
        val blue = midMagicMove { x ->
            NodeSpec(
                id = "group",
                frame = FrameSpec(x = x, y = 0.0, w = 300.0, h = FRAME_H),
                stack = ContainerPayload(
                    children = listOf(
                        NodeSpec(
                            id = "t",
                            frame = FrameSpec(x = 0.0, y = 0.0, w = 300.0, h = FRAME_H),
                            text = text("Ow", layout = TextLayouts.BOX, surface = SurfaceSpec(fill = Fill.Solid("#0000FF"))),
                        ),
                    ),
                ),
            )
        }.inkRows(2)!!
        assertTrue(blue.last < FRAME_H.toInt() / 2, "the box is only as tall as one line, was $blue")
    }

    @Test
    fun `a text area that changes its vertical alignment starts the magic move where it was`() {
        val start = magicMoveAt(0.02f, ::bottomToTop).inkRows(0)!!
        val middle = magicMoveAt(0.5f, ::bottomToTop).inkRows(0)!!
        assertTrue(start.last >= FRAME_H.toInt() - 40, "the text starts at the bottom, was $start")
        val centre = (middle.first + middle.last) / 2
        assertTrue(centre in (FRAME_H.toInt() / 2 - 16)..(FRAME_H.toInt() / 2 + 16), "half way, the text is half way, was $middle")
    }

    @Test
    fun `a text area inside a moving container that changes its vertical alignment starts where it was`() {
        val start = magicMoveAt(0.02f) { x, slide -> inMovingGroup(bottomToTop(x, slide), x) }.inkRows(0)!!
        val middle = magicMoveAt(0.5f) { x, slide -> inMovingGroup(bottomToTop(x, slide), x) }.inkRows(0)!!
        assertTrue(start.last >= FRAME_H.toInt() - 40, "the text starts at the bottom, was $start")
        val centre = (middle.first + middle.last) / 2
        assertTrue(centre in (FRAME_H.toInt() / 2 - 16)..(FRAME_H.toInt() / 2 + 16), "half way, the text is half way, was $middle")
    }

    /** A text area aligned to [align] whose text goes from one line to two lines. */
    private fun growingText(align: String): (Double, Int) -> NodeSpec = { x, slide ->
        NodeSpec(
            id = "t",
            frame = FrameSpec(x = x, y = 0.0, w = 300.0, h = FRAME_H),
            text = text(if (slide == 0) "Ow" else "Ow\nOw", verticalAlign = align),
        )
    }

    @Test
    fun `a text area whose text grows keeps each end of a magic move where it rests`() {
        for (align in listOf(TextVerticalAligns.BOTTOM, TextVerticalAligns.MIDDLE)) {
            val node = growingText(align)
            val restFrom = renderStill(listOf(node(0.0, 0))).inkRows(0)!!
            val restTo = renderStill(listOf(node(0.0, 1))).inkRows(0)!!
            val start = magicMoveAt(0.02f, node).inkRows(0)!!
            val end = magicMoveAt(0.98f, node).inkRows(0)!!
            assertTrue(abs(start.last - restFrom.last) <= 4, "$align: the one line starts where it rests ($restFrom), was $start")
            assertTrue(abs(end.last - restTo.last) <= 4, "$align: the two lines end where they rest ($restTo), was $end")
        }
    }

    /** A container with a multiline text box placed low enough that its text runs past the container's bottom. */
    private fun boxNearStackBottom(x: Double) = NodeSpec(
        id = "group",
        frame = FrameSpec(x = x, y = 0.0, w = 300.0, h = 100.0),
        stack = ContainerPayload(
            children = listOf(
                NodeSpec(
                    id = "t",
                    frame = FrameSpec(x = 0.0, y = 40.0, w = 200.0),
                    text = text("Ow Ow Ow Ow Ow", layout = TextLayouts.BOX, surface = SurfaceSpec(fill = Fill.Solid("#0000FF"))),
                ),
            ),
        ),
    )

    @Test
    fun `a text box near the bottom of a stack keeps the full height of its text`() {
        val blue = renderStill(listOf(boxNearStackBottom(0.0))).blueSurfaceRows()!!
        assertTrue(blue.first in 38..42, "the box starts at its y, was $blue")
        assertTrue(blue.last > 100 + TEXT_SIZE.toInt(), "the box surface runs past the stack bottom with its text, was $blue")
    }

    @Test
    fun `a text box near the bottom of a moving stack keeps the full height of its text during a magic move`() {
        val blue = midMagicMove(::boxNearStackBottom).blueSurfaceRows()!!
        assertTrue(blue.last > 100 + TEXT_SIZE.toInt(), "the box surface runs past the stack bottom with its text, was $blue")
    }

    @Test
    fun `a text box without a width stays on one line where a text area wraps`() {
        val long = "Ow Ow Ow Ow Ow Ow Ow"
        val area = renderStill(listOf(NodeSpec(id = "t", frame = FrameSpec(x = 0.0, y = 0.0), text = text(long)))).inkRows(0)!!
        val box = renderStill(
            listOf(NodeSpec(id = "t", frame = FrameSpec(x = 0.0, y = 0.0), text = text(long, layout = TextLayouts.BOX))),
        ).inkRows(0)!!

        assertTrue(area.last - area.first > TEXT_SIZE * 1.5, "the area wraps at the stage width, was $area")
        assertTrue(box.last - box.first < TEXT_SIZE * 1.5, "the box stays on one line, was $box")
    }

    @Test
    fun `a text box without a width inside a narrow container stays on one line`() {
        fun inGroup(layout: String?) = listOf(
            NodeSpec(
                id = "group",
                frame = FrameSpec(x = 0.0, y = 0.0, w = 160.0, h = FRAME_H),
                stack = ContainerPayload(
                    children = listOf(NodeSpec(id = "t", frame = FrameSpec(x = 0.0, y = 0.0), text = text("Ow Ow Ow Ow Ow Ow Ow", layout = layout))),
                ),
            ),
        )
        val area = renderStill(inGroup(null)).inkRows(0)!!
        val box = renderStill(inGroup(TextLayouts.BOX)).inkRows(0)!!

        assertTrue(area.last - area.first > TEXT_SIZE * 1.5, "the area wraps, was $area")
        assertTrue(box.last - box.first < TEXT_SIZE * 1.5, "the box stays on one line, was $box")
    }

    @Test
    fun `only a text box without a width lays out unbounded`() {
        val box = NodeSpec(id = "b", frame = FrameSpec(x = 10.0, y = 0.0), text = text("Ow", layout = TextLayouts.BOX))
        val sizedBox = box.copy(frame = FrameSpec(x = 10.0, y = 0.0, w = 120.0))
        val area = box.copy(text = text("Ow"))

        assertEquals(Int.MAX_VALUE, resolveStackChildMaxWidthPx(box, 400))
        assertEquals(Int.MAX_VALUE, box.textMaxWidthPx(400))
        assertEquals(120, resolveStackChildMaxWidthPx(sizedBox, 400))
        assertEquals(120, sizedBox.textMaxWidthPx(400))
        assertEquals(390, resolveStackChildMaxWidthPx(area, 400), "an area keeps the parent width minus x")
        assertEquals(400, area.textMaxWidthPx(400), "an area keeps the width its parent gives")
    }

    private companion object {
        const val STAGE_W = 480
        const val STAGE_H = 240
        const val FRAME_H = 200.0
        const val TEXT_SIZE = 48.0
    }
}
