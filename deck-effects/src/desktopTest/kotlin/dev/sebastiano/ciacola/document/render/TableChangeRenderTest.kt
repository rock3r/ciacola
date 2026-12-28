package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A `change` build that sets `table` moves the table from the old cells to the new ones. The stage is
 * 480x270 and black, the table fills it, the text is white and header cells are red.
 */
class TableChangeRenderTest {

    private fun harness(nodes: String, beats: Int = 2): DocumentStageHarness {
        val json = """
            {
              "format": 1, "id": "table-change", "title": "Table change",
              "stage": { "width": 480, "height": 270 },
              "themes": { "t": { "colors": { "background": "#000000", "foreground": "#FFFFFF", "surface": "#FF0000", "border": "#000000" } } },
              "defaultTheme": "t",
              "slides": [{ "id": "s", "beats": [${List(beats) { "{}" }.joinToString()}], "nodes": [$nodes] }]
            }
        """.trimIndent()
        return DocumentStageHarness(assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(json)).document)
    }

    private fun node(table: String, builds: String) =
        """{ "id": "t", "frame": { "x": 0, "y": 0, "w": 480, "h": 270 }, "table": $table, "builds": [$builds] }"""

    private fun change(set: String, beat: Int = 1) =
        """{ "kind": "change", "beat": $beat, "durationMs": 1000, "curve": "linear", "set": { "table": $set } }"""

    /** A table that goes from [from] to [to] in 1 s, at a constant speed. */
    private fun changing(from: String, to: String) = harness(node(from, change(to)))

    /** A table of [rows] where every cell is a red header cell without visible text. */
    private fun filled(rows: String) = """{ "rows": $rows, "headerRows": 9, "textColor": "#00000000" }"""

    private fun plain(rows: String, more: String = "") = """{ "rows": $rows, "headerRows": 0$more }"""

    private fun DocumentStageHarness.at(fraction: Float, fromBeat: Int = 0): RenderedFrame = seekSegment(valueStateIndex(0, fromBeat), fraction)

    private fun RenderedFrame.red(x: Int, y: Int): Int = pixelRgba(x, y)[0]

    /** The box around the text in the rows of pixels [ys], and its brightest pixel. */
    private class Ink(val left: Int, val top: Int, val right: Int, val bottom: Int, val peak: Int) {
        val height get() = bottom - top
        val width get() = right - left
    }

    private fun RenderedFrame.ink(ys: IntRange = 0 until height): Ink {
        var ink = Ink(width, height, 0, 0, 0)
        for (y in ys) for (x in 0 until width) {
            val level = pixelRgba(x, y)[1]
            if (level > 60) ink = Ink(minOf(ink.left, x), minOf(ink.top, y), maxOf(ink.right, x + 1), maxOf(ink.bottom, y + 1), maxOf(ink.peak, level))
        }
        return ink
    }

    private val half = 105..150
    private val whole = 245..255

    @Test
    fun `the text size halfway is between both sizes, and the text stays solid`() {
        changing(plain("""[["MMMM"]]""", """, "textSize": 20"""), """{ "textSize": 60 }""").use { h ->
            val before = h.jumpAndSettle(Storyboard.Index(0, 0)).ink()
            val after = h.jumpAndSettle(Storyboard.Index(0, 1)).ink()
            val middle = h.at(0.5f).ink()
            assertTrue(after.height > before.height * 2, "the text grows from ${before.height} to ${after.height}")
            assertEquals((before.height + after.height) / 2f, middle.height.toFloat(), 3f, "the height of the text halfway")
            assertEquals((before.width + after.width) / 2f, middle.width.toFloat(), 4f, "the width of the text halfway")
            assertTrue(middle.peak in whole, "the text does not fade: ${middle.peak}")
            // Next to its ends, the text is as large and as far as it is at rest there.
            for ((fraction, rest) in listOf(0.001f to before, 0.999f to after)) {
                val near = h.at(fraction).ink()
                val sides = listOf(near.left - rest.left, near.top - rest.top, near.right - rest.right, near.bottom - rest.bottom)
                assertTrue(sides.all { it in -1..1 }, "at $fraction the text is off by $sides")
            }
        }
    }

    @Test
    fun `a new row fades in while the others make room, and a row that goes away does the opposite`() {
        val two = filled("""[["A"], ["B"]]""")
        val three = filled("""[["A"], ["X"], ["B"]]""")
        for ((from, to) in listOf(two to three, three to two)) {
            changing(from, to).use { h ->
                val middle = h.at(0.5f)
                // The third row is 0 high in one table and 90 in the other: now it goes from about 113 to 157.
                assertTrue(middle.red(240, 135) in half, "the row is half visible: ${middle.red(240, 135)}")
                assertTrue(middle.red(240, 120) in half && middle.red(240, 150) in half, "the row is half as high")
                assertTrue(middle.red(240, 105) in whole && middle.red(240, 165) in whole, "the other rows are solid next to it")
            }
        }
    }

    @Test
    fun `a new column fades in while the others make room, and a column that goes away does the opposite`() {
        val two = filled("""[["A", "B"]]""")
        val three = filled("""[["A", "X", "B"]]""")
        for ((from, to) in listOf(two to three, three to two)) {
            changing(from, to).use { h ->
                // The column is 0 wide in one table and 160 in the other: now it goes from 200 to 280.
                val levels = listOf(190, 210, 240, 270, 290).map { h.at(0.5f).red(it, 135) }
                assertTrue(levels[0] in whole && levels[4] in whole, "the other columns are solid next to it: $levels")
                assertTrue(levels.subList(1, 4).all { it in half }, "the column is half visible and half as wide: $levels")
            }
        }
    }

    @Test
    fun `a cell that stays is solid on its way to its new place`() {
        changing(plain("""[["MM"], ["MMMM"]]"""), """{ "rows": [["MM"], ["L"], ["MMMM"]] }""").use { h ->
            val before = h.jumpAndSettle(Storyboard.Index(0, 0)).ink(165..269)
            val after = h.jumpAndSettle(Storyboard.Index(0, 1)).ink(185..269)
            val middle = h.at(0.5f).ink(165..269)
            assertTrue(after.top - before.top > 15, "the row moves down: ${before.top} to ${after.top}")
            assertEquals((before.top + after.top) / 2f, middle.top.toFloat(), 1.5f, "halfway it is between both places")
            assertEquals(before.height.toFloat(), middle.height.toFloat(), 1.5f, "the text is drawn once")
            assertTrue(middle.peak in whole, "the text does not fade: ${middle.peak}")
        }
    }

    @Test
    fun `a cell whose text changes fades from the old text to the new one`() {
        changing(plain("""[["MMMM"]]""", """, "textSize": 80"""), """{ "rows": [["LLLL"]] }""").use { h ->
            val before = h.jumpAndSettle(Storyboard.Index(0, 0))
            val after = h.jumpAndSettle(Storyboard.Index(0, 1))
            val middle = h.at(0.5f)
            var old = 0
            var new = 0
            for (y in 0 until before.height) for (x in 0 until before.width) {
                val was = before.red(x, y)
                val will = after.red(x, y)
                if (was > 250 && will < 5) old++ else if (was < 5 && will > 250) new++ else continue
                assertTrue(middle.red(x, y) in half, "at $x, $y the text goes from $was to $will, and is ${middle.red(x, y)}")
            }
            assertTrue(old > 100 && new > 100, "both texts have pixels of their own: $old and $new")
        }
    }

    @Test
    fun `text that breaks into other lines stays solid and swaps its lines halfway`() {
        changing(plain("""[["MMMM MMMM", ""]]""", """, "textSize": 40"""), """{ "columnWidths": [3, 1] }""").use { h ->
            val early = h.at(0.4f).ink()
            val late = h.at(0.6f).ink()
            assertTrue(early.height > late.height * 1.5f, "two lines, then one: ${early.height} and ${late.height}")
            assertTrue(early.peak in whole && late.peak in whole, "the text does not fade: ${early.peak} and ${late.peak}")
        }
    }

    @Test
    fun `next to its ends a change draws what the table draws at rest there`() {
        val from = """{ "rows": [["Tool", "Time"], ["Gradle", "41 s"], ["Bazel", "55 s"]], "columnAlign": ["start", "end"], "lineColor": "#00FF00" }"""
        val to = """{ "rows": [["Tool", "Time"], ["Maven", "63 s"], ["Gradle", "6 s"], ["Bazel", "55 s"]], "columnWidths": [2, 1], "banded": true, "headerFill": "#0000FF" }"""
        changing(from, to).use { h ->
            val before = h.jumpAndSettle(Storyboard.Index(0, 0))
            val after = h.jumpAndSettle(Storyboard.Index(0, 1))
            assertFramesEqual(before, h.at(0f), "at 0")
            assertFramesEqual(after, h.at(1f), "at 1")
            // The text can be a tiny part of a pixel away, which can change the soft edges of its letters.
            assertFramesEqual(before, h.at(0.0001f), "just after the start", tolerance = 72)
            assertFramesEqual(after, h.at(0.9999f), "just before the end", tolerance = 72)
        }
    }

    @Test
    fun `a change that is sought or played backwards draws the same`() {
        val from = filled("""[["A"], ["B"]]""")
        val to = """{ "rows": [["A"], ["X"], ["B"]] }"""
        val expected = changing(from, to).use { it.at(0.5f) }
        changing(from, to).use { h ->
            h.jumpAndSettle(Storyboard.Index(0, 1))
            h.at(0.8f)
            assertFramesEqual(expected, h.at(0.5f), "sought from later in the change")
            val rest = h.jumpAndSettle(Storyboard.Index(0, 0))
            h.jumpAndSettle(Storyboard.Index(0, 1))
            val (middle, _) = h.advanceAndCaptureAt(AdvanceDirection.Backward, 0.5f)
            assertTrue(middle.red(240, 135) in 95..160, "halfway back the row is half visible: ${middle.red(240, 135)}")
            assertFramesEqual(rest, h.renderCurrent(), "back at rest")
        }
    }

    @Test
    fun `two changes on one step play one after the other`() {
        val builds = change("""{ "rows": [["A"], ["X"], ["B"]] }""") + ", " + change("""{ "rows": [["A"], ["B"]] }""")
        harness(node(filled("""[["A"], ["B"]]"""), builds)).use { h ->
            val levels = listOf(0.25f, 0.499f, 0.75f).map { h.at(it).red(240, 135) }
            assertTrue(levels[0] in half, "the row comes in: $levels")
            assertTrue(levels[1] in whole, "the row is there: $levels")
            assertTrue(levels[2] in half, "the row goes away: $levels")
        }
    }

    @Test
    fun `a change keeps a row hidden that a build by row has not brought in yet`() {
        val builds = """{ "kind": "enter", "beat": 1, "effect": "dissolve", "by": "row", "perBeat": true, "durationMs": 1000, "curve": "linear" }, """ +
            change("""{ "headerFill": "#0000FF" }""", beat = 2)
        harness(node(filled("""[["A"], ["B"], ["C"]]"""), builds), beats = 5).use { h ->
            val frames = List(19) { h.at((it + 1) / 20f, fromBeat = 1) }
            assertTrue(
                frames.any { f -> f.pixelRgba(240, 45).let { it[0] in 30..225 && it[2] in 30..225 } },
                "the first row goes from red to blue: ${frames.map { it.pixelRgba(240, 45).toList() }}",
            )
            assertTrue(frames.all { f -> f.pixelRgba(240, 225).take(3).all { it <= 5 } }, "the third row waits for its step")
        }
    }

    @Test
    fun `a table in a group changes like one on the slide`() {
        val table = node(filled("""[["A"], ["B"]]"""), change("""{ "rows": [["A"], ["X"], ["B"]] }"""))
        val expected = harness(table).use { it.at(0.5f) }
        val group = """{ "id": "g", "frame": { "x": 0, "y": 0, "w": 480, "h": 270 }, "stack": { "children": [$table] } }"""
        val actual = harness(group).use { it.at(0.5f) }
        assertTrue(actual.red(240, 135) in half, "the new row is half visible: ${actual.red(240, 135)}")
        assertFramesEqual(expected, actual, "in a group")
    }
}
