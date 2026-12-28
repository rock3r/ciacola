package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.ChartType
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.CrossSlideGeometry
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.GradientSpec
import dev.sebastiano.ciacola.document.GradientStop
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlidePaletteSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TablePayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertSame

/** A Magic Move between slides with different palettes blends from the old colours to the new ones. */
class MagicMovePaletteColorTest {

    private val red = SlidePaletteSpec(ink = "#FF0000", accent = "#FF0000")
    private val blue = SlidePaletteSpec(ink = "#0000FF", accent = "#0000FF")

    private fun accentBox(id: String, x: Double, y: Double, w: Double, h: Double) = NodeSpec(
        id = id,
        frame = FrameSpec(x, y, w, h),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("accent")),
    )

    private fun deck(nodesA: List<NodeSpec>, nodesB: List<NodeSpec> = nodesA, paletteB: String = "blue") = DeckDocument(
        id = "palette-move",
        stage = compactStage(400, 240),
        palettes = mapOf("red" to red, "blue" to blue),
        slides = listOf(
            SlideSpec(
                id = "a",
                palette = "red",
                background = Fill.Solid("#000000"),
                transition = TransitionSpec(
                    type = TransitionType.MagicMove,
                    durationMs = 1000,
                    curve = Curve.Linear,
                    fadeUnmatched = true,
                ),
                nodes = nodesA,
            ),
            SlideSpec(id = "b", palette = paletteB, background = Fill.Solid("#000000"), nodes = nodesB),
        ),
    )

    /**
     * Checks the colour [pick] reads just after the move starts, halfway, and just before it ends.
     * Fills and strokes mix their colours the way Compose does. Text fades from one drawing to the other ([crossFades]).
     */
    private fun assertBlends(doc: DeckDocument, label: String, crossFades: Boolean = false, pick: (RenderedFrame) -> Color) {
        DocumentStageHarness(doc).use { h ->
            val cross = h.crossFromStateIndex(0)
            for (t in listOf(0.01f, 0.5f, 0.99f)) {
                val mixed = if (crossFades) Color(red = 1f - t, green = 0f, blue = t) else lerp(Color.Red, Color.Blue, t)
                val (r, g, b) = listOf(mixed.red, mixed.green, mixed.blue).map { (it * 255f).roundToInt() }
                assertColorNear(pick(h.seekSegment(cross, t)), r, g, b, tolerance = 12, label = "$label at $t")
            }
        }
    }

    /** The most solid pixel of the text: its colour without the smoothed edges. */
    private fun inkColor(frame: RenderedFrame): Color {
        var best = Color.Black
        for (y in 0 until frame.height) for (x in 0 until frame.width) {
            val c = frame.pixelColor(x, y)
            if (c.red + c.green + c.blue > best.red + best.green + best.blue) best = c
        }
        return best
    }

    private fun textDeck(text: TextPayload) =
        deck(listOf(NodeSpec(id = "label", frame = FrameSpec(20.0, 40.0, 360.0, 160.0), text = text.copy(size = 100.0, weight = 800))))

    @Test
    fun `a shape fill blends from the old palette to the new one`() {
        assertBlends(deck(listOf(accentBox("box", 20.0, 20.0, 100.0, 100.0))), "fill") { it.pixelColor(70, 70) }
    }

    @Test
    fun `gradient stops blend from the old palette to the new one`() {
        val gradient = Fill.Gradient(GradientSpec(stops = listOf(GradientStop(0.0, "accent"), GradientStop(1.0, "accent"))))
        val node = NodeSpec(
            id = "box",
            frame = FrameSpec(20.0, 20.0, 100.0, 100.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = gradient),
        )
        assertBlends(deck(listOf(node)), "gradient") { it.pixelColor(70, 70) }
    }

    @Test
    fun `the default stroke of a line blends from the old palette to the new one`() {
        val line = NodeSpec(
            id = "line",
            frame = FrameSpec(20.0, 100.0, 200.0, 4.0),
            shape = ShapePayload(geometry = ShapeGeometry.Line),
        )
        assertBlends(deck(listOf(line)), "line", pick = this::inkColor)
    }

    @Test
    fun `an explicit stroke blends from the old palette to the new one`() {
        val node = NodeSpec(
            id = "box",
            frame = FrameSpec(20.0, 20.0, 100.0, 100.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect, stroke = StrokeSpec(color = "accent", width = 20.0)),
        )
        assertBlends(deck(listOf(node)), "stroke", pick = this::inkColor)
    }

    @Test
    fun `a mark without a colour blends from the old accent to the new one`() {
        // Black text, so the only colour on the slide is the underline's.
        val text = NodeSpec(
            id = "label",
            frame = FrameSpec(20.0, 40.0, 360.0, 120.0),
            text = TextPayload(RichTextValue.Plain("MMM"), color = "#000000", size = 60.0),
        )
        val mark = NodeSpec(id = "mark", mark = MarkPayload(anchor = "label", style = MarkStyles.UNDERLINE, thickness = 0.4))
        assertBlends(deck(listOf(text, mark)), "mark", pick = this::inkColor)
        val box = NodeSpec(id = "box", frame = FrameSpec(0.0, 0.0, 400.0, 240.0), stack = ContainerPayload(children = listOf(text, mark)))
        assertBlends(deck(listOf(box)), "mark in a stack", pick = this::inkColor)
    }

    @Test
    fun `text with a palette colour blends`() {
        assertBlends(textDeck(TextPayload(RichTextValue.Plain("MM"), color = "accent")), "accent text", crossFades = true, pick = this::inkColor)
    }

    @Test
    fun `text without a colour blends from the old ink to the new one`() {
        assertBlends(textDeck(TextPayload(RichTextValue.Plain("MM"))), "plain text", crossFades = true, pick = this::inkColor)
    }

    @Test
    fun `a coloured run of a text blends`() {
        val runs = RichTextValue.Runs(listOf(TextRun(text = "MM", color = "accent")))
        assertBlends(textDeck(TextPayload(runs, color = "#000000")), "text run", crossFades = true, pick = this::inkColor)
    }

    @Test
    fun `a container surface and its matched child blend`() {
        fun box(surface: SurfaceSpec?, child: NodeSpec) = NodeSpec(
            id = "box",
            frame = FrameSpec(20.0, 20.0, 200.0, 100.0),
            stack = ContainerPayload(children = listOf(child), surface = surface),
        )
        val child = accentBox("child", 0.0, 0.0, 60.0, 60.0)
        assertBlends(deck(listOf(box(SurfaceSpec(fill = Fill.Solid("accent")), child))), "surface") { it.pixelColor(180, 90) }
        assertBlends(deck(listOf(box(null, child))), "child") { it.pixelColor(50, 50) }
    }

    private fun inStack(child: NodeSpec) =
        NodeSpec(id = "box", frame = FrameSpec(0.0, 0.0, 400.0, 240.0), stack = ContainerPayload(children = listOf(child)))

    /** One empty header cell, so every pixel inside it has the header colour. */
    private fun table(headerFill: String, text: String = "") = NodeSpec(
        id = "table",
        frame = FrameSpec(20.0, 20.0, 200.0, 100.0),
        table = TablePayload(rows = listOf(listOf(text)), headerFill = headerFill),
    )

    /** One slice, so the whole ring has the first colour. The middle is empty. */
    private fun pie(colors: List<String> = emptyList()) = NodeSpec(
        id = "pie",
        frame = FrameSpec(20.0, 20.0, 200.0, 200.0),
        chart = ChartPayload(ChartType.Pie, listOf("A"), listOf(ChartSeries("S", listOf(1.0))), colors),
    )

    @Test
    fun `a table blends from the old palette to the new one`() {
        for (node in listOf(table("accent"), inStack(table("accent")))) {
            assertBlends(deck(listOf(node)), "table in ${node.id}", crossFades = true) { it.pixelColor(60, 40) }
        }
    }

    @Test
    fun `a chart blends from the old palette to the new one`() {
        for (node in listOf(pie(), inStack(pie()))) {
            assertBlends(deck(listOf(node)), "chart in ${node.id}", crossFades = true) { it.pixelColor(200, 120) }
        }
    }

    @Test
    fun `a code card in a stack blends from the old palette to the new one`() {
        val code = NodeSpec(
            id = "code",
            frame = FrameSpec(0.0, 0.0, 200.0, 100.0),
            code = CodePayload(
                value = "x",
                fit = "fillWidth",
                surface = SurfaceSpec(fill = Fill.Solid("accent"), padding = PaddingSpec(30.0, 30.0, 30.0, 30.0)),
            ),
        )
        // The pixel is in the padding at the lower right, away from the code.
        assertBlends(deck(listOf(inStack(code))), "code card") { it.pixelColor(185, 85) }
    }

    @Test
    fun `a table and a chart that change on the new slide blend with one palette too`() {
        val tables = deck(listOf(table("#FF0000")), listOf(table("#0000FF")), paletteB = "red")
        assertBlends(tables, "table", crossFades = true) { it.pixelColor(60, 40) }
        val charts = deck(listOf(pie(listOf("#FF0000"))), listOf(pie(listOf("#0000FF"))), paletteB = "red")
        assertBlends(charts, "chart", crossFades = true) { it.pixelColor(200, 120) }
    }

    @Test
    fun `what a table keeps stays solid while its text changes`() {
        val doc = deck(listOf(table("#FFFFFF", "A")), listOf(table("#FFFFFF", "B")), paletteB = "red")
        DocumentStageHarness(doc).use { h ->
            val cross = h.crossFromStateIndex(0)
            for (t in listOf(0.01f, 0.5f, 0.99f)) {
                assertColorNear(h.seekSegment(cross, t).pixelColor(150, 40), 255, 255, 255, tolerance = 2, label = "header at $t")
            }
        }
    }

    @Test
    fun `a child of the old slide keeps the old palette while it fades out`() {
        fun box(vararg children: NodeSpec) = NodeSpec(
            id = "box",
            frame = FrameSpec(20.0, 20.0, 200.0, 100.0),
            stack = ContainerPayload(children = children.toList()),
        )
        val shared = accentBox("shared", 120.0, 0.0, 60.0, 60.0)
        val doc = deck(listOf(box(accentBox("old", 0.0, 0.0, 60.0, 60.0), shared)), listOf(box(shared)))
        DocumentStageHarness(doc).use { h ->
            val cross = h.crossFromStateIndex(0)
            assertColorNear(h.seekSegment(cross, 0.01f).pixelColor(50, 50), 255, 0, 0, tolerance = 12, label = "first frame")
            assertColorNear(h.seekSegment(cross, 0.5f).pixelColor(50, 50), 128, 0, 0, tolerance = 12, label = "middle")
            assertColorNear(h.seekSegment(cross, 0.99f).pixelColor(50, 50), 0, 0, 0, tolerance = 12, label = "last frame")
        }
    }

    @Test
    fun `slides with the same palette keep the same pairs`() {
        val doc = deck(listOf(accentBox("box", 20.0, 20.0, 100.0, 100.0)), paletteB = "red")
        val pairs = CrossSlideGeometry.matchCrossSlidePairs(doc.slides[0], doc.slides[1], doc.stage).pairs
        val resolver = DocumentColorResolver(themeSpec = null, baseTheme = resolveDeckTheme(doc), slidePaletteSpec = red)
        assertSame(pairs, pairs.withOutgoingPalette(outgoing = resolver, incoming = resolver.copy()))
    }
}
