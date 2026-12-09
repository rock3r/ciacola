package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.HeadStyle
import dev.sebastiano.ciacola.document.LineHeads
import dev.sebastiano.ciacola.document.LineShapeDefaults
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RepeatLayouts
import dev.sebastiano.ciacola.document.RepeatSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.Vec2
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A line shape draws on the stage. A line inside a `w × h` frame runs along the frame's diagonal,
 * from the top-left corner to the bottom-right one. A frame 4 px tall or less (or twice the stroke
 * width) draws a horizontal line across its middle, and a frame that narrow draws a vertical one.
 * A line without a stroke draws with the default line stroke, because a line has no area to fill.
 */
class LineShapeRenderTest {

    private fun doc(vararg nodes: NodeSpec) = DeckDocument(
        id = "line-shape",
        stage = compactStage(1000, 500),
        slides = listOf(
            SlideSpec(id = "a", background = Fill.Solid("#000000"), beats = listOf(BeatSpec()), nodes = nodes.toList()),
        ),
    )

    private fun line(
        id: String,
        frame: FrameSpec,
        stroke: StrokeSpec? = StrokeSpec(color = "#FFFFFF", width = 4.0),
        fill: Fill? = null,
        heads: LineHeads? = null,
        repeat: RepeatSpec? = null,
        rotation: Double = 0.0,
    ) = NodeSpec(
        id = id,
        frame = frame,
        rotation = rotation,
        shape = ShapePayload(geometry = ShapeGeometry.Line, fill = fill, stroke = stroke, heads = heads),
        repeat = repeat,
    )

    private fun render(tag: String, vararg nodes: NodeSpec): RenderedFrame = DocumentStageHarness(doc(*nodes)).use { h ->
        h.settle(4).also { frame ->
            System.getenv("CIACOLA_LINE_SHAPE_OUT")?.let { writePng(frame, File(it, "$tag.png")) }
        }
    }

    /** Whether any pixel within [radius] of ([x], [y]) is brighter than the black background. */
    private fun RenderedFrame.inkNear(x: Int, y: Int, radius: Int = 2): Boolean {
        for (dy in -radius..radius) for (dx in -radius..radius) {
            val p = pixelRgba(x + dx, y + dy)
            if (maxOf(p[0], p[1], p[2]) > 60) return true
        }
        return false
    }

    @Test
    fun `a line with a fill and no stroke still draws with the default line stroke`() {
        // The reported case: a 280 × 180 line with an accent fill and no stroke drew nothing at all.
        val frame = render(
            "fill-no-stroke",
            line("l", FrameSpec(100.0, 100.0, 280.0, 180.0), stroke = null, fill = Fill.Solid("accent")),
        )
        assertTrue(frame.inkNear(100 + 140, 100 + 90), "the line crosses the middle of its frame")
        assertTrue(frame.inkNear(102, 101), "the line starts at the top-left corner")
        assertTrue(frame.inkNear(378, 279), "the line ends at the bottom-right corner")
        assertFalse(frame.inkNear(370, 110, radius = 4), "the frame is not filled")
    }

    @Test
    fun `a line draws horizontally, vertically and diagonally inside its frame`() {
        val frame = render(
            "directions",
            line("h", FrameSpec(50.0, 50.0, 300.0, 4.0)),
            line("v", FrameSpec(450.0, 50.0, 4.0, 300.0)),
            line("d", FrameSpec(550.0, 50.0, 300.0, 200.0)),
            // A diagonal turned by 90° runs from the top-right corner to the bottom-left one.
            line("r", FrameSpec(550.0, 300.0, 300.0, 150.0), rotation = 90.0),
        )
        assertTrue(frame.inkNear(60, 52) && frame.inkNear(340, 52), "horizontal line spans its frame")
        assertFalse(frame.inkNear(200, 70, radius = 4), "horizontal line stays on its row")
        assertTrue(frame.inkNear(452, 60) && frame.inkNear(452, 340), "vertical line spans its frame")
        assertFalse(frame.inkNear(470, 200, radius = 4), "vertical line stays in its column")
        assertTrue(frame.inkNear(700, 150), "diagonal crosses the middle")
        assertTrue(frame.inkNear(580, 70) && frame.inkNear(820, 230), "diagonal runs top-left to bottom-right")
        assertFalse(frame.inkNear(820, 70, radius = 4) || frame.inkNear(580, 230, radius = 4), "the other diagonal is empty")
        // The 300 × 150 frame centred on (700, 375), turned by 90°, covers x 625..775 and y 225..525.
        assertTrue(frame.inkNear(700, 375), "turned diagonal crosses the middle")
        assertTrue(frame.inkNear(765, 245, radius = 4), "turned diagonal reaches the top-right")
        assertFalse(frame.inkNear(635, 245, radius = 4), "turned diagonal leaves the top-left empty")
    }

    @Test
    fun `line heads draw at the right end and point outwards`() {
        val frame = render(
            "heads",
            line("end", FrameSpec(100.0, 100.0, 300.0, 4.0), heads = LineHeads(HeadStyle.None, HeadStyle.Filled)),
            line("start", FrameSpec(100.0, 250.0, 300.0, 4.0), heads = LineHeads(HeadStyle.Open, HeadStyle.None)),
            line("diag", FrameSpec(550.0, 100.0, 300.0, 300.0), heads = LineHeads(HeadStyle.Filled, HeadStyle.Filled)),
        )
        // A head is wider than the 4 px stroke: it shows ink 6 px above and below the line's axis.
        assertTrue(frame.inkNear(390, 96, radius = 1) && frame.inkNear(390, 108, radius = 1), "end head at the right end")
        assertFalse(frame.inkNear(110, 96, radius = 1) || frame.inkNear(110, 108, radius = 1), "no head at the left end")
        assertTrue(frame.inkNear(110, 246, radius = 1) && frame.inkNear(110, 258, radius = 1), "start head at the left end")
        assertFalse(frame.inkNear(390, 246, radius = 1) || frame.inkNear(390, 258, radius = 1), "no head at the right end")
        // The tip of each head sits on the line's end: no ink past the right end of the end-head line.
        assertFalse(frame.inkNear(410, 102, radius = 2), "the end head does not overshoot the end point")
        // The diagonal runs from (550, 100) to (850, 400). 10 px back from each end, the heads show ink
        // 6 px to each side of the line, where the 4 px stroke alone leaves the background.
        assertTrue(frame.inkNear(847, 389, radius = 1) && frame.inkNear(839, 397, radius = 1), "diagonal end head")
        assertTrue(frame.inkNear(561, 103, radius = 1) && frame.inkNear(553, 111, radius = 1), "diagonal start head")
        assertFalse(frame.inkNear(704, 246, radius = 1) || frame.inkNear(696, 254, radius = 1), "no head in the middle")
    }

    @Test
    fun `a repeated line draws its grid copies`() {
        val frame = render(
            "repeat-grid",
            line(
                "l",
                FrameSpec(400.0, 200.0, 100.0, 60.0),
                stroke = null,
                fill = Fill.Solid("accent"),
                repeat = RepeatSpec(layout = RepeatLayouts.GRID, columns = 3, rows = 3, spacing = Vec2(250.0, 150.0)),
            ),
        )
        for (dx in listOf(-250, 0, 250)) for (dy in listOf(-150, 0, 150)) {
            assertTrue(frame.inkNear(450 + dx, 230 + dy), "the copy at ($dx, $dy) draws its line")
        }
    }

    @Test
    fun `a line without a stroke animates its width from the default line stroke`() {
        val frame = FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 0.0)
        val from = line("l", frame, stroke = null)
        val to = line("l", frame, stroke = LineShapeDefaults.STROKE.copy(width = 12.0))
        val d = doc(from)
        val colors = DocumentColorResolver(themeSpec = null, baseTheme = resolveDeckTheme(d))
        val quarter = interpolateDocumentNodeProperties(from, to, 0.25f, colors).shape?.stroke
        assertEquals(6.0, quarter?.width, "a quarter of the way from 4 px to 12 px")
    }
}
