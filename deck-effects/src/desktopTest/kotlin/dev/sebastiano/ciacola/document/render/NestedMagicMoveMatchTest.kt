package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Children of a travelling container pair by their `match` key, like elements directly on a slide. */
class NestedMagicMoveMatchTest {

    private fun shape(id: String, frame: FrameSpec, match: String?, color: String = "#FFFFFF") = NodeSpec(
        id = id,
        match = match,
        frame = frame,
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid(color)),
    )

    /** A white square at x..x+100, y 200..300. */
    private fun square(id: String, x: Double, match: String? = null) = shape(id, FrameSpec(x, 200.0, 100.0, 100.0), match)

    /** A stack over the whole stage. */
    private fun group(id: String, vararg children: NodeSpec, match: String? = "card") = NodeSpec(
        id = id,
        match = match,
        frame = FrameSpec(0.0, 0.0, 1000.0, 500.0),
        stack = ContainerPayload(children = children.toList()),
    )

    private fun deck(from: List<NodeSpec>, to: List<NodeSpec>) = DeckDocument(
        id = "nested-match",
        stage = compactStage(1000, 500),
        slides = listOf(
            SlideSpec(
                id = "a",
                background = Fill.Solid("#000000"),
                nodes = from,
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 400, curve = Curve.Linear),
            ),
            SlideSpec(id = "b", background = Fill.Solid("#000000"), nodes = to),
        ),
    )

    private fun frameAt(fraction: Float, from: List<NodeSpec>, to: List<NodeSpec>): RenderedFrame =
        DocumentStageHarness(deck(from, to)).use { h ->
            h.settle(4)
            h.seekSegment(h.crossFromStateIndex(0), fraction)
        }

    /** Red channel at the centre of the square that starts at [x]. */
    private fun RenderedFrame.redAt(x: Int): Int = pixelRgba(x + 50, 250)[0]

    private fun RenderedFrame.assertSolid(x: Int) = assertTrue(redAt(x) > 200, "a solid square is at $x (red ${redAt(x)})")

    private fun RenderedFrame.assertFading(x: Int) = assertTrue(redAt(x) in 40..220, "a square fades at $x (red ${redAt(x)})")

    private fun RenderedFrame.assertEmpty(x: Int) = assertTrue(redAt(x) < 20, "nothing is at $x (red ${redAt(x)})")

    @Test
    fun `a keyed child of a stack moves when the ids differ`() {
        val mid = frameAt(
            0.5f,
            listOf(group("g-a", square("s-a", 100.0, "dot"))),
            listOf(group("g-b", square("s-b", 700.0, "dot"))),
        )
        mid.assertSolid(400)
        mid.assertEmpty(100)
        mid.assertEmpty(700)
    }

    @Test
    fun `a keyed child moves at any depth`() {
        val mid = frameAt(
            0.5f,
            listOf(group("g-a", group("inner-a", square("s-a", 100.0, "dot"), match = "inner"))),
            listOf(group("g-b", group("inner-b", square("s-b", 700.0, "dot"), match = "inner"))),
        )
        mid.assertSolid(400)
        mid.assertEmpty(100)
        mid.assertEmpty(700)
    }

    @Test
    fun `a keyed child of a row moves when the ids differ`() {
        // A black spacer puts the square at x 100 on the first slide and at x 500 on the second.
        fun row(side: String, spacer: Double) = NodeSpec(
            id = "row-$side",
            match = "card",
            frame = FrameSpec(0.0, 200.0, 1000.0, 100.0),
            row = ContainerPayload(
                children = listOf(
                    shape("pad-$side", FrameSpec(w = spacer, h = 100.0), "pad", color = "#000000"),
                    shape("s-$side", FrameSpec(w = 100.0, h = 100.0), "dot"),
                ),
            ),
        )
        val mid = frameAt(0.5f, listOf(row("a", 100.0)), listOf(row("b", 500.0)))
        mid.assertSolid(300)
        mid.assertEmpty(100)
        mid.assertEmpty(500)
    }

    @Test
    fun `a keyed child of a column moves when the ids differ`() {
        // The square is at y 100 on the first slide and at y 300 on the second.
        fun column(side: String, spacer: Double) = NodeSpec(
            id = "column-$side",
            match = "card",
            frame = FrameSpec(400.0, 0.0, 100.0, 500.0),
            column = ContainerPayload(
                children = listOf(
                    shape("pad-$side", FrameSpec(w = 100.0, h = spacer), "pad", color = "#000000"),
                    shape("s-$side", FrameSpec(w = 100.0, h = 100.0), "dot"),
                ),
            ),
        )
        val mid = frameAt(0.5f, listOf(column("a", 100.0)), listOf(column("b", 300.0)))
        assertTrue(mid.pixelRgba(450, 250)[0] > 200, "the square is halfway (red ${mid.pixelRgba(450, 250)[0]})")
        assertTrue(mid.pixelRgba(450, 350)[0] < 20, "nothing is at the end yet (red ${mid.pixelRgba(450, 350)[0]})")
    }

    private fun text(id: String, x: Double, match: String?) = NodeSpec(
        id = id,
        match = match,
        frame = FrameSpec(x, 200.0, 250.0, 100.0),
        text = TextPayload(RichTextValue.Plain("Move"), size = 60.0, color = "#FFFFFF"),
    )

    @Test
    fun `a keyed text child moves when the ids differ`() {
        val mid = frameAt(
            0.5f,
            listOf(group("g-a", text("t-a", 50.0, "words"))),
            listOf(group("g-b", text("t-b", 700.0, "words"))),
        )
        fun bright(columns: IntRange) = columns.sumOf { x -> (150 until 350).count { y -> mid.pixelRgba(x, y)[0] > 200 } }
        assertTrue(bright(375 until 625) > 30, "the text is halfway (${bright(375 until 625)} bright pixels)")
        assertEquals(0, bright(50 until 300), "no text is left at the start")
        assertEquals(0, bright(700 until 950), "no text is at the end yet")
    }

    @Test
    fun `children with one id and different keys do not pair`() {
        val mid = frameAt(
            0.5f,
            listOf(group("g", square("s", 100.0, "one"))),
            listOf(group("g", square("s", 700.0, "two"))),
        )
        mid.assertFading(100)
        mid.assertFading(700)
        mid.assertEmpty(400)
    }

    @Test
    fun `a child that has a key on one slide only does not pair`() {
        for ((fromKey, toKey) in listOf("one" to null, null to "one")) {
            val mid = frameAt(
                0.5f,
                listOf(group("g", square("s", 100.0, fromKey))),
                listOf(group("g", square("s", 700.0, toKey))),
            )
            mid.assertFading(100)
            mid.assertFading(700)
            mid.assertEmpty(400)
        }
    }

    @Test
    fun `the first children with a duplicate key pair and the others fade`() {
        val mid = frameAt(
            0.5f,
            listOf(group("g-a", square("a1", 100.0, "dot"), square("a2", 250.0, "dot"))),
            listOf(group("g-b", square("b1", 700.0, "dot"), square("b2", 850.0, "dot"))),
        )
        mid.assertSolid(400)
        mid.assertFading(250)
        mid.assertFading(850)
        mid.assertEmpty(100)
        mid.assertEmpty(700)
    }

    /** Guards the rule that lint reports for a duplicate key; it holds without nested keys too. */
    @Test
    fun `a child does not pair by a key that an earlier element outside its container has`() {
        val mid = frameAt(
            0.5f,
            listOf(square("first", 850.0, "dot"), group("g-a", square("s-a", 100.0, "dot"))),
            listOf(group("g-b", square("s-b", 700.0, "dot"))),
        )
        mid.assertFading(100)
        mid.assertFading(700)
        mid.assertEmpty(400)
    }

    /** Two boxes at [y] that a yellow connector joins, all in one container. */
    private fun linked(side: String, y: Double, linkMatch: String?) = group(
        "g-$side",
        shape("left-$side", FrameSpec(100.0, y, 100.0, 100.0), "left", color = "#3B82F6"),
        shape("right-$side", FrameSpec(800.0, y, 100.0, 100.0), "right", color = "#3B82F6"),
        NodeSpec(
            id = "link-$side",
            match = linkMatch,
            connector = ConnectorPayload(from = "left-$side", to = "right-$side", stroke = StrokeSpec(color = "#FACC15", width = 10.0)),
        ),
    )

    /** Whether the connector draws at [y], halfway between its boxes. */
    private fun RenderedFrame.yellowAt(y: Int): Boolean = pixelRgba(500, y).let { it[0] > 100 && it[1] > 80 && it[2] < 80 }

    @Test
    fun `an outgoing connector follows keyed children that get other ids`() {
        // The centres of the boxes go from y 100 to y 400, so at 30% they are at y 190.
        val frame = frameAt(0.3f, listOf(linked("a", 50.0, null)), listOf(group("g-b", *linked("b", 350.0, null).children.dropLast(1).toTypedArray())))
        assertTrue(frame.yellowAt(190), "the connector is between the moving boxes (${frame.pixelRgba(500, 190).toList()})")
    }

    @Test
    fun `a keyed connector follows keyed children in both halves of the move`() {
        val from = listOf(linked("a", 50.0, "link"))
        val to = listOf(linked("b", 350.0, "link"))
        for ((fraction, y) in listOf(0.3f to 190, 0.7f to 310)) {
            val frame = frameAt(fraction, from, to)
            assertTrue(frame.yellowAt(y), "the connector is between the moving boxes at $fraction (${frame.pixelRgba(500, y).toList()})")
        }
    }

    @Test
    fun `a connector to a child that leaves or enters a travelling container draws while both fade`() {
        val hub = shape("hub", FrameSpec(100.0, 200.0, 100.0, 100.0), "hub", color = "#3B82F6")
        val child = shape("child", FrameSpec(800.0, 200.0, 100.0, 100.0), null, color = "#3B82F6")
        val link = NodeSpec(id = "link", connector = ConnectorPayload(from = "hub", to = "child", stroke = StrokeSpec(color = "#FACC15", width = 10.0)))
        val inner = group("inner", child, match = null)
        for ((where, content) in listOf("in the container" to child, "deeper" to inner)) {
            val with = listOf(hub, group("g-with", content), link)
            val without = listOf(hub, group("g-without"))
            val leaving = frameAt(0.2f, with, without)
            assertTrue(leaving.yellowAt(250), "$where, leaving: ${leaving.pixelRgba(500, 250).toList()}")
            val entering = frameAt(0.8f, without, with)
            assertTrue(entering.yellowAt(250), "$where, entering: ${entering.pixelRgba(500, 250).toList()}")
        }
    }

    @Test
    fun `an outgoing mark follows a keyed text child that gets another id`() {
        val mark = NodeSpec(
            id = "m",
            mark = MarkPayload(anchor = "t-a", start = 0, end = 4, color = "#FF0000", opacity = 1.0, shape = MarkStyles.SHAPE_RECT),
        )
        val from = listOf(mark, group("g-a", text("t-a", 50.0, "words")))
        val to = listOf(group("g-b", text("t-b", 650.0, "words")))
        fun left(fraction: Float): Int {
            val frame = frameAt(fraction, from, to)
            val x = (0 until frame.width).firstOrNull { x -> (150 until 350).any { y -> frame.pixelRgba(x, y).let { it[0] > 100 && it[1] < 60 } } }
            return assertNotNull(x, "the mark draws at $fraction")
        }
        // At 30% of the way, 600 px long, the text has moved 180 px.
        val moved = left(0.3f) - left(0f)
        assertTrue(moved in 160..200, "the mark moves with its text ($moved px)")
    }

    @Test
    fun `specimens with one id and different keys do not share their state`() {
        fun nodes(key: String) = listOf(
            group("g", NodeSpec(id = "s", match = key, frame = FrameSpec(0.0, 0.0, 100.0, 100.0), specimen = SpecimenPayload(ref = "demo"))),
        )
        fun slots(fromKey: String, toKey: String): List<String?> {
            val cache = DocumentRenderCache(deck(nodes(fromKey), nodes(toKey)), reducedMotion = false, specimens = DeckSpecimenRegistry.Empty, themeName = null)
            return listOf("a", "b").map { cache.movableSpecimenSlotKeys[MovableSpecimenKey(it, "s", "demo")] }
        }
        val paired = slots("one", "one")
        assertEquals(paired[0], paired[1], "a specimen that travels keeps its slot")
        val apart = slots("one", "two")
        assertNotEquals(apart[0], apart[1], "specimens that do not pair have their own slots")
    }
}
