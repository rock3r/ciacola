package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** The padding and the corner radius of a surface, while a change or a Magic Move goes from one to another. */
class SurfaceBlendTest {

    private val black = Fill.Solid("#000000")
    private val blue = Fill.Solid("#0000FF")
    private val red = Fill.Solid("#FF0000")
    private val plain = DocumentRenderConfig(baseDensity = 1f, fontsDir = bundledFontsDirPath())

    /** The frames of a change at [fractions], between the slide at rest before it and after it. */
    private fun change(
        node: NodeSpec,
        set: String,
        vararg fractions: Float,
        inside: (NodeSpec) -> NodeSpec = { it },
        config: DocumentRenderConfig = plain,
    ): List<RenderedFrame> {
        val build = Build.Change(beat = 1, durationMs = 1000, curve = Curve.Linear, set = Json.parseToJsonElement(set).jsonObject)
        val nodes = listOf(inside(node.copy(builds = listOf(build))))
        val slide = SlideSpec(id = "a", background = black, beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes)
        val deck = DeckDocument(id = "surface-change", stage = compactStage(1000, 400), slides = listOf(slide))
        return DocumentStageHarness(deck, initialConfig = config).use { h ->
            val before = h.settle(6)
            val moving = fractions.map { h.seekSegment(h.valueStateIndex(0, 0), it) }
            listOf(before) + moving + h.jumpAndSettle(Storyboard.Index(0, 1), 8)
        }
    }

    /** The frames of a Magic Move at [fractions], between the two slides at rest. */
    private fun move(from: NodeSpec, to: NodeSpec, vararg fractions: Float): List<RenderedFrame> {
        val transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear)
        val slides = listOf(
            SlideSpec(id = "a", background = black, transition = transition, nodes = listOf(from)),
            SlideSpec(id = "b", background = black, nodes = listOf(to)),
        )
        return DocumentStageHarness(DeckDocument(id = "surface-move", stage = compactStage(1000, 400), slides = slides)).use { h ->
            val before = h.settle(6)
            val moving = fractions.map { h.seekSegment(h.crossFromStateIndex(0), it) }
            listOf(before) + moving + h.jumpAndSettle(Storyboard.Index(1, 0), 8)
        }
    }

    private fun assertNear(expected: Double, actual: Int, tolerance: Double, what: String) =
        assertTrue(abs(expected - actual) <= tolerance, "$what: expected about $expected but was $actual")

    /** Checks that [values] go evenly from the first one to the last one, over a distance of about [distance]. */
    private fun assertEven(values: List<Int>, fractions: FloatArray, distance: Int, what: String) {
        assertNear(distance.toDouble(), values.last() - values.first(), 4.0, "$what: the whole way")
        fractions.forEachIndexed { i, t ->
            assertNear(values.first() + (values.last() - values.first()) * t.toDouble(), values[i + 1], 5.0, "$what at $t")
        }
    }

    /** The first moving frame, two on each side of the middle, and the last moving frame. */
    private val along = floatArrayOf(0.01f, 0.25f, 0.45f, 0.55f, 0.75f, 0.99f)

    private fun RenderedFrame.isWhite(x: Int, y: Int) = pixelRgba(x, y).let { it[0] > 128 && it[1] > 128 }

    private fun RenderedFrame.whiteLeft() = (0 until width).first { x -> (0 until height).any { isWhite(x, it) } }

    private fun RenderedFrame.whiteTop() = (0 until height).first { y -> (0 until width).any { isWhite(it, y) } }

    private fun RenderedFrame.whiteBottom() = (0 until height).last { y -> (0 until width).any { isWhite(it, y) } }

    private fun padded(all: Double) = SurfaceSpec(fill = blue, padding = PaddingSpec(all))

    // Padding

    private fun container(kind: String, surface: SurfaceSpec?): NodeSpec {
        val child = NodeSpec(
            id = "child",
            frame = if (kind == "stack") FrameSpec(0.0, 0.0, 50.0, 50.0) else FrameSpec(w = 50.0, h = 50.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FFFFFF")),
        )
        val payload = ContainerPayload(surface = surface, children = listOf(child))
        val node = NodeSpec(id = "c", frame = FrameSpec(100.0, 50.0, 600.0, 300.0))
        return when (kind) {
            "stack" -> node.copy(stack = payload)
            "row" -> node.copy(row = payload)
            else -> node.copy(column = payload)
        }
    }

    @Test
    fun `the surface padding of a container moves its children evenly along a change`() {
        for (kind in listOf("stack", "row", "column")) {
            val wider = change(container(kind, padded(20.0)), """{"$kind":{"surface":{"padding":100}}}""", *along)
            assertEven(wider.map { it.whiteLeft() }, along, 80, "$kind")
            val added = change(container(kind, null), """{"$kind":{"surface":{"fill":"#0000FF","padding":80}}}""", *along)
            assertEven(added.map { it.whiteLeft() }, along, 80, "$kind that gets a surface")
            val removed = change(container(kind, padded(80.0)), """{"$kind":{"surface":null}}""", *along)
            assertEven(removed.map { it.whiteLeft() }, along, -80, "$kind that loses its surface")
        }
    }

    @Test
    fun `a Magic Move counts the surface padding of a container once`() {
        val frames = move(container("stack", padded(20.0)), container("stack", padded(100.0)), *along)
        assertEven(frames.map { it.whiteLeft() }, along, 80, "stack")
    }

    private fun text(surface: SurfaceSpec?, frame: FrameSpec? = FrameSpec(100.0, 50.0, 700.0), value: String = "HHHHH") = NodeSpec(
        id = "t",
        frame = frame,
        text = TextPayload(RichTextValue.Plain(value), size = 40.0, color = "#FFFFFF", surface = surface),
    )

    @Test
    fun `the surface padding moves a text evenly along a change`() {
        val wider = change(text(padded(20.0)), """{"text":{"surface":{"padding":100}}}""", *along)
        assertEven(wider.map { it.whiteLeft() }, along, 80, "text, sideways")
        assertEven(wider.map { it.whiteTop() }, along, 80, "text, down")
        val added = change(text(null), """{"text":{"surface":{"fill":"#0000FF","padding":80}}}""", *along)
        assertEven(added.map { it.whiteLeft() }, along, 80, "text that gets a surface")
        val removed = change(text(padded(80.0)), """{"text":{"surface":null}}""", *along)
        assertEven(removed.map { it.whiteLeft() }, along, -80, "text that loses its surface")
    }

    @Test
    fun `the surface padding moves a text evenly along a Magic Move`() {
        val wider = move(text(padded(20.0)), text(padded(100.0)), *along)
        assertEven(wider.map { it.whiteLeft() }, along, 80, "text, sideways")
        assertEven(wider.map { it.whiteTop() }, along, 80, "text, down")
        val added = move(text(null), text(padded(80.0)), *along)
        assertEven(added.map { it.whiteLeft() }, along, 80, "text that gets a surface")
        val removed = move(text(padded(80.0)), text(null), *along)
        assertEven(removed.map { it.whiteLeft() }, along, -80, "text that loses its surface")
    }

    /**
     * The two words fit on one line before the change, and need two after it. The second word goes down
     * along the whole change. If the text wrapped again inside the moving padding, it would jump instead.
     */
    @Test
    fun `a text keeps the line breaks of both ends while its padding changes`() {
        val sides = """{"text":{"surface":{"padding":{"left":80,"right":80}}}}"""
        val none = SurfaceSpec(fill = blue)
        val words = "HHHHH NNNNN"
        val column = { child: NodeSpec ->
            NodeSpec(id = "c", frame = FrameSpec(100.0, 50.0, 400.0, 300.0), column = ContainerPayload(children = listOf(child)))
        }
        val cases = mapOf(
            "text with a width" to change(text(none, FrameSpec(100.0, 50.0, 400.0), words), sides, *along),
            "text as wide as its column" to change(text(none, null, words), sides, *along, inside = column),
        )
        for ((what, frames) in cases) {
            val bottoms = frames.map { it.whiteBottom() }
            val line = bottoms.last() - bottoms.first()
            assertTrue(line > 25, "$what: the change adds a line (it moves the last line by $line px)")
            assertEven(bottoms, along, line, what)
        }
    }

    @Test
    fun `a text that keeps its lines holds them while its padding changes`() {
        // One word on each line at both ends.
        val frames = change(
            text(SurfaceSpec(fill = blue), FrameSpec(100.0, 50.0, 230.0), "HHHHH NNNNN"),
            """{"text":{"surface":{"padding":{"left":30,"right":10}}}}""",
            *along,
        )
        assertEven(frames.map { it.whiteLeft() }, along, 30, "sideways")
        assertEven(frames.map { it.whiteBottom() }, along, 0, "down")
    }

    /** Where the code starts: the first column inside the border that differs from the card. */
    private fun RenderedFrame.codeLeft(): Int {
        val card = pixelRgba(70, 200)
        return (60 until 940).first { x ->
            (100 until 300).any { y -> pixelRgba(x, y).let { p -> (0..2).any { abs(p[it] - card[it]) > 60 } } }
        }
    }

    @Test
    fun `the padding of code blends with that of the default card`() {
        fun code(surface: SurfaceSpec?) = NodeSpec(
            id = "code",
            frame = FrameSpec(50.0, 50.0, 900.0, 300.0),
            code = CodePayload(value = "HHHH", surface = surface),
        )
        val config = DocumentRenderConfig(fontsDir = bundledFontsDirPath())
        // The padding of the default card is 72.
        val wide = """"padding":{"left":172,"top":72,"right":72,"bottom":72}"""
        val fill = Fill.Solid("codeBackground")
        val cases = listOf(
            Triple("no surface to a surface", null, """{"fill":"codeBackground","cornerRadius":40,$wide}""") to 100,
            Triple("no padding to a padding", SurfaceSpec(fill = fill), "{$wide}") to 100,
            Triple("a padding to no padding", SurfaceSpec(fill = fill, padding = PaddingSpec(172.0, 72.0, 72.0, 72.0)), """{"padding":null}""") to -100,
            Triple("a surface to no surface", SurfaceSpec(fill = fill, padding = PaddingSpec(172.0, 72.0, 72.0, 72.0)), "null") to -100,
            Triple("a padding to a padding", SurfaceSpec(fill = fill, padding = PaddingSpec(72.0)), "{$wide}") to 100,
        )
        for ((case, distance) in cases) {
            val (what, surface, set) = case
            val frames = change(code(surface), """{"code":{"surface":$set}}""", *along, config = config)
            assertEven(frames.map { it.codeLeft() }, along, distance, what)
        }
    }

    // Corner radius

    private fun RenderedFrame.isRed(x: Int, y: Int) = pixelRgba(x, y).let { it[0] > 128 && it[1] < 100 && it[2] < 100 }

    /** The radius of the corner at (100, 50), from how far the surface starts along the diagonal. */
    private fun RenderedFrame.cornerRadius(): Int {
        val inset = (0 until 300).first { isRed(100 + it, 50 + it) }
        return (inset / (1 - 1 / sqrt(2.0))).toInt()
    }

    /** The larger radius a surface of this size can draw. Reads the size along the two sides that start at the corner. */
    private fun RenderedFrame.pillRadius(): Int {
        val right = (0 until width).last { x -> (0 until height).any { isRed(x, it) } } + 1
        val bottom = (0 until height).last { y -> (0 until width).any { isRed(it, y) } } + 1
        return min(right - 100, bottom - 50) / 2
    }

    /** One pixel along the diagonal is about 3.4 pixels of radius. */
    private fun assertRadius(expected: Double, frame: RenderedFrame, what: String) = assertNear(expected, frame.cornerRadius(), 12.0, what)

    private fun assertPillOpensAndCloses(what: String, kind: String, node: (Double) -> NodeSpec) {
        val between = floatArrayOf(0.1f, 0.25f, 0.45f, 0.55f, 0.75f, 0.9f)
        for ((from, to) in listOf(999.0 to 0.0, 0.0 to 999.0)) {
            val frames = change(node(from), """{"$kind":{"surface":{"cornerRadius":$to}}}""", *between)
            val pill = frames.first().pillRadius()
            assertTrue(pill > 80, "$what is large enough to measure (half of its short side is $pill)")
            between.forEachIndexed { i, t ->
                val share = if (from > to) 1.0 - t else t.toDouble()
                assertRadius(pill * share, frames[i + 1], "$what from $from to $to at $t")
            }
        }
    }

    /** A stack with a child of 400 by 300. Without a size of its own, the stack fills the rest of the stage. */
    private fun stack(radius: Double, sized: Boolean, surface: SurfaceSpec = SurfaceSpec(fill = red)): NodeSpec {
        val child = NodeSpec(
            id = "child",
            frame = FrameSpec(0.0, 0.0, 400.0, 300.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = surface.fill ?: black),
        )
        return NodeSpec(
            id = "s",
            frame = if (sized) FrameSpec(100.0, 50.0, 400.0, 300.0) else FrameSpec(100.0, 50.0),
            stack = ContainerPayload(surface = surface.copy(cornerRadius = radius), children = listOf(child)),
        )
    }

    @Test
    fun `the radius of a pill changes evenly`() {
        // The child fills the stack, so its corners show the clip of the surface.
        assertPillOpensAndCloses("a stack that follows its child", "stack") { stack(it, sized = false) }
        assertPillOpensAndCloses("a stack with a size", "stack") { stack(it, sized = true) }
        val outline = SurfaceSpec(stroke = StrokeSpec(color = "#FF0000", width = 8.0))
        assertPillOpensAndCloses("an outline", "stack") { stack(it, sized = false, surface = outline) }
        assertPillOpensAndCloses("a text", "text") {
            text(SurfaceSpec(fill = red, cornerRadius = it, padding = PaddingSpec(100.0)), FrameSpec(100.0, 50.0))
        }
    }

    @Test
    fun `two pills stay a pill and two small radii blend as they are`() {
        for (sized in listOf(false, true)) {
            for (frame in change(stack(500.0, sized), """{"stack":{"surface":{"cornerRadius":900}}}""", 0.1f, 0.4f, 0.8f)) {
                assertRadius(frame.pillRadius().toDouble(), frame, "two pills (sized: $sized)")
            }
            val frames = change(stack(120.0, sized), """{"stack":{"surface":{"cornerRadius":40}}}""", 0.25f, 0.75f)
            assertRadius(100.0, frames[1], "a quarter of the way (sized: $sized)")
            assertRadius(60.0, frames[2], "three quarters of the way (sized: $sized)")
        }
    }
}
