package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.TableAlign
import dev.sebastiano.ciacola.document.TablePayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** `table` nodes draw a deterministic grid in the theme's colours (#166). */
class TableRenderTest {

    /** A 480x270 stage with a full-stage 3x3 table: rows are 90 high, columns 160 wide. */
    private fun deck(
        background: String,
        foreground: String,
        table: String,
        builds: String = "[]",
        slideExtra: String = "",
        extraNodes: String = "",
    ) = """
        {
          "format": 1, "id": "table-test", "title": "Table test",
          "stage": { "width": 480, "height": 270 },
          "palettes": { "p": { "ink": "#000000", "surface": "#0000FF", "border": "#FFFF00" } },
          "themes": { "t": { "colors": { "background": "$background", "foreground": "$foreground", "surface": "#FF0000", "border": "#00FF00" } } },
          "defaultTheme": "t",
          "slides": [{
            "id": "s", "beats": [{}, {}],$slideExtra
            "nodes": [$extraNodes{
              "id": "t", "frame": { "x": 0, "y": 0, "w": 480, "h": 270 },
              "table": $table,
              "builds": $builds
            }]
          }]
        }
    """.trimIndent()

    private val cells = """[["Head A", "Head B", "Head C"], ["MMMM", "", "x"], ["", "WWWW", ""]]"""

    private fun render(json: String, beat: Int = 0): RenderedFrame {
        val doc = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(json)).document
        return DocumentStageHarness(doc).use { h -> h.jumpAndSettle(Storyboard.Index(0, beat)) }
    }

    /** Pixels in the box whose colour is within [tolerance] of [rgb] on every channel. */
    private fun RenderedFrame.count(x0: Int, y0: Int, x1: Int, y1: Int, rgb: Triple<Int, Int, Int>, tolerance: Int = 40): Int {
        var n = 0
        for (y in y0 until y1) for (x in x0 until x1) {
            val p = pixelRgba(x, y)
            if (kotlin.math.abs(p[0] - rgb.first) <= tolerance && kotlin.math.abs(p[1] - rgb.second) <= tolerance && kotlin.math.abs(p[2] - rgb.third) <= tolerance) n++
        }
        return n
    }

    private val red = Triple(255, 0, 0)
    private val green = Triple(0, 255, 0)
    private val white = Triple(255, 255, 255)
    private val black = Triple(0, 0, 0)

    @Test
    fun `the header row sits on the surface colour, rules use the border colour and text the foreground`() {
        val frame = render(deck("#000000", "#FFFFFF", """{ "rows": $cells }"""))
        // Header row (y 0..90) is filled with the theme surface; the body rows are not.
        assertTrue(frame.count(4, 4, 476, 86, red) > 20_000, "the header row is filled with surface")
        assertEquals(0, frame.count(4, 100, 476, 260, red), "body rows have no fill")
        // A rule in the theme border colour runs under each row but the last.
        assertTrue(frame.count(0, 85, 480, 95, green) > 400, "a thick rule under the header")
        assertTrue(frame.count(0, 175, 480, 185, green) > 200, "a rule under the first body row")
        assertEquals(0, frame.count(0, 255, 480, 270, green), "no rule under the last row")
        // Text in the theme foreground: the filled cells have it, the empty ones do not.
        assertTrue(frame.count(0, 100, 160, 175, white) > 50, "'MMMM' is drawn in the first body row")
        assertEquals(0, frame.count(170, 100, 320, 175, white), "the empty cell draws no text")
        assertTrue(frame.count(160, 190, 320, 265, white) > 50, "'WWWW' is drawn in the middle column")
    }

    @Test
    fun `a light theme draws dark text, so the table reads in light and dark themes`() {
        val frame = render(deck("#FFFFFF", "#000000", """{ "rows": $cells, "headerRows": 0 }"""))
        assertTrue(frame.count(0, 100, 160, 175, black) > 50, "body text uses the dark foreground")
        assertEquals(0, frame.count(4, 4, 476, 86, red), "no header fill with headerRows 0")
    }

    @Test
    fun `column alignment and widths place the text`() {
        val table = """{ "rows": [["MM", "MM"]], "headerRows": 0, "columnWidths": [3, 1], "columnAlign": ["end", "start"] }"""
        val frame = render(deck("#000000", "#FFFFFF", table))
        // Column 0 is 360 wide and right-aligned: its text ends near x=360, far from the left edge.
        assertEquals(0, frame.count(0, 0, 200, 270, white), "end-aligned text leaves the start of the wide column empty")
        assertTrue(frame.count(250, 0, 360, 270, white) > 30, "end-aligned text sits at the end of the wide column")
        assertTrue(frame.count(360, 0, 420, 270, white) > 30, "start-aligned text sits at the start of the narrow column")
        assertEquals(TableAlign.End, TablePayload(columnAlign = listOf(TableAlign.End)).columnAlign.single())
    }

    @Test
    fun `token and hex colour overrides replace the theme defaults`() {
        val table = """{ "rows": $cells, "headerFill": "#0000FF", "lineColor": "foreground", "banded": true, "bandFill": "#FFFF00" }"""
        val frame = render(deck("#000000", "#FFFFFF", table))
        assertTrue(frame.count(4, 4, 476, 86, Triple(0, 0, 255)) > 20_000, "headerFill replaces surface")
        assertEquals(0, frame.count(0, 0, 480, 270, green), "lineColor replaces border")
        // Body rows 0 and 1: the second body row (y 180..270) is banded.
        assertTrue(frame.count(4, 190, 476, 265, Triple(255, 255, 0)) > 15_000, "the second body row is banded")
        assertEquals(0, frame.count(4, 100, 476, 170, Triple(255, 255, 0)), "the first body row is not banded")
    }

    @Test
    fun `a change build replaces the cells and the frame is deterministic`() {
        val builds = """[{ "kind": "change", "beat": 1, "durationMs": 400, "set": { "table": { "rows": [["Head A", "Head B", "Head C"], ["", "", ""], ["", "WWWW", ""]] } } }]"""
        val json = deck("#000000", "#FFFFFF", """{ "rows": $cells }""", builds)
        val before = render(json, beat = 0)
        val after = render(json, beat = 1)
        assertTrue(before.count(0, 100, 160, 175, white) > 50, "the first body cell has text before the change")
        assertEquals(0, after.count(0, 100, 160, 175, white), "the change cleared it")
        assertFramesEqual(before, render(json, beat = 0), "the same beat draws the same pixels")
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `cell text is real text, so PDF export keeps it as selectable text`() = runComposeUiTest {
        val look = TableLook(TextStyle(color = Color.White), TextStyle(color = Color.White), Color.Gray, Color.DarkGray, Color.Gray, 4f)
        setContent { TableGrid(TablePayload(rows = listOf(listOf("Build", "Time"), listOf("Gradle", "41 s"))), look, Modifier.size(400.dp, 200.dp)) }
        // The PDF exporter writes an invisible text layer from each node's text layout result.
        val node = onNodeWithText("Gradle").fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        assertEquals("Gradle", layouts.single().layoutInput.text.text)
    }

    @Test
    fun `a change ends after its own time, also when another build makes the step longer`() {
        val builds = """[{ "kind": "change", "beat": 1, "durationMs": 400, "set": { "table": { "rows": [["Head A", "Head B", "Head C"], ["", "", ""], ["", "WWWW", ""]] } } }]"""
        // An empty 1x1 table that enters over 2 s makes the step run long after the change.
        val longer = """{ "id": "pad", "frame": { "x": 0, "y": 0, "w": 1, "h": 1 }, "table": { "rows": [[""]] }, "builds": [{ "kind": "enter", "beat": 1, "effect": "dissolve", "durationMs": 2000 }] }, """
        val doc = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(deck("#000000", "#FFFFFF", """{ "rows": $cells }""", builds, extraNodes = longer))).document
        DocumentStageHarness(doc).use { h ->
            val early = h.seekSegment(h.valueStateIndex(0, 0), 0.25f)
            assertEquals(0, early.count(0, 100, 160, 175, white), "the change has ended at 500 ms, so the first body cell is empty")
        }
    }

    @Test
    fun `a slide palette sets the default text, surface and border of a table`() {
        val frame = render(deck("#808080", "#FFFFFF", """{ "rows": $cells }""", slideExtra = """ "palette": "p","""))
        assertTrue(frame.count(4, 4, 476, 86, Triple(0, 0, 255)) > 20_000, "the header row uses the palette surface")
        assertEquals(0, frame.count(0, 0, 480, 270, red), "not the theme surface")
        assertTrue(frame.count(0, 175, 480, 185, Triple(255, 255, 0)) > 200, "rules use the palette border")
        assertEquals(0, frame.count(0, 0, 480, 270, green), "not the theme border")
        assertTrue(frame.count(0, 100, 160, 175, black) > 50, "body text uses the palette ink")
        assertEquals(0, frame.count(0, 100, 160, 175, white), "not the theme foreground")
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `12-unit text on two lines fits a 30-unit row at any display density`() = runComposeUiTest {
        val doc = DeckDocument(id = "line-height", slides = emptyList())
        val theme = resolveDeckTheme(doc, null)
        val resolver = DocumentColorResolver(themeSpec = null, baseTheme = theme)
        val table = TablePayload(rows = listOf(listOf("WWWW WWWW")), headerRows = 0, textSize = 12.0)
        for (d in listOf(1f, 2f)) {
            val density = Density(d)
            val look = tableLook(table, theme, resolver, density)
            // One line is 12 * 1.2 = 14.4 units, so two lines need 28.8 of the 30 the row has.
            assertEquals(12f * TablePayload.LINE_HEIGHT_FACTOR.toFloat(), with(density) { look.text.lineHeight.toPx() }, 0.01f, "line height at density $d")
        }
        setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            val look = tableLook(table, theme, resolver, density)
            // 70 units wide: the two words wrap onto two lines.
            with(density) { TableGrid(table, look, Modifier.size(70f.toDp(), 30f.toDp())) }
        }
        val layouts = mutableListOf<TextLayoutResult>()
        onNodeWithText("WWWW WWWW").fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        val layout = layouts.single()
        assertEquals(2, layout.lineCount, "the text wraps onto two lines")
        assertFalse(layout.hasVisualOverflow, "both lines fit the row: ${layout.size}")
    }

    @Test
    fun `a change follows its curve, with a linear and with an eased one`() {
        for (curve in listOf("linear", "easeInOut")) {
            val builds = """[{ "kind": "change", "beat": 1, "durationMs": 400, "curve": "$curve", "set": { "table": { "rows": [["Head A", "Head B", "Head C"], ["", "", ""], ["", "WWWW", ""]] } } }]"""
            val doc = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(deck("#000000", "#FFFFFF", """{ "rows": $cells }""", builds))).document
            DocumentStageHarness(doc).use { h ->
                val step = h.valueStateIndex(0, 0)
                val early = h.seekSegment(step, 0.1f)
                assertTrue(early.count(0, 100, 160, 175, white) > 50, "$curve: 40 ms into the change, the old text still shows")
                val late = h.seekSegment(step, 0.9f)
                assertEquals(0, late.count(0, 100, 160, 175, white), "$curve: 40 ms before the end, the old text is almost gone")
            }
        }
    }
}
