package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Table builds deliver rows, columns and cells piece by piece (#166). */
class TablePieceRenderTest {

    /**
     * A 480x270 stage with a 3x3 table whose cells are all header cells, so every cell is filled
     * with the theme surface (red) over a black background. Rows are 90 high, columns 160 wide.
     */
    private fun harness(build: String, beats: Int, headerRows: Int = 3): DocumentStageHarness {
        val json = """
            {
              "format": 1, "id": "table-pieces", "title": "Table pieces",
              "stage": { "width": 480, "height": 270 },
              "themes": { "t": { "colors": { "background": "#000000", "foreground": "#000000", "surface": "#FF0000", "border": "#000000" } } },
              "defaultTheme": "t",
              "slides": [{
                "id": "s", "beats": [${List(beats) { "{}" }.joinToString()}],
                "nodes": [{
                  "id": "t", "frame": { "x": 0, "y": 0, "w": 480, "h": 270 },
                  "table": { "rows": [["", "", ""], ["", "", ""], ["", "", ""]], "headerRows": $headerRows },
                  "builds": [$build]
                }]
              }]
            }
        """.trimIndent()
        return DocumentStageHarness(assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(json)).document)
    }

    /** The mean red level (0..255) inside one cell, away from its rules. */
    private fun RenderedFrame.cell(row: Int, column: Int): Int {
        var sum = 0
        var n = 0
        for (y in row * 90 + 10 until row * 90 + 80) for (x in column * 160 + 10 until column * 160 + 150) {
            sum += pixelRgba(x, y)[0]
            n++
        }
        return sum / n
    }

    private fun RenderedFrame.rows() = List(3) { r -> cell(r, 1) }

    private fun RenderedFrame.columns() = List(3) { c -> cell(1, c) }

    private fun assertLevels(expected: List<IntRange>, actual: List<Int>, message: String) {
        assertTrue(expected.zip(actual).all { (range, v) -> v in range }, "$message: $actual")
    }

    private val full = 245..255
    private val none = 0..10
    private val part = 20..235

    @Test
    fun `by row fades each row in after the one before`() {
        harness("""{ "kind": "enter", "beat": 1, "effect": "dissolve", "by": "row", "durationMs": 1000, "curve": "linear" }""", beats = 2).use { h ->
            assertLevels(listOf(none, none, none), h.jumpAndSettle(Storyboard.Index(0, 0)).rows(), "hidden before the build")
            assertLevels(listOf(full, full, full), h.jumpAndSettle(Storyboard.Index(0, 1)).rows(), "every row at rest")
            val enter = h.valueStateIndex(0, 0)
            // Row 0 plays 0..1000 ms, row 1 1000..2000, row 2 2000..3000.
            val mid = h.seekSegment(enter, 0.5f)
            assertLevels(listOf(full, part, none), mid.rows(), "row 0 in place, row 1 arriving, row 2 waiting")
            assertFramesEqual(mid, h.seekSegment(enter, 0.5f), "the same moment draws the same frame")
        }
    }

    @Test
    fun `by column with reverse starts at the last column`() {
        val build = """{ "kind": "enter", "beat": 1, "effect": "dissolve", "by": "column", "durationMs": 1000, "curve": "linear", "stagger": { "reverse": true } }"""
        harness(build, beats = 2).use { h ->
            assertLevels(listOf(none, part, full), h.seekSegment(h.valueStateIndex(0, 0), 0.5f).columns(), "column 2 first, then 1")
        }
    }

    @Test
    fun `by cell goes row by row, and a stagger overlaps the cells`() {
        val build = """{ "kind": "enter", "beat": 1, "effect": "dissolve", "by": "cell", "durationMs": 900, "curve": "linear", "stagger": { "ms": 100 } }"""
        harness(build, beats = 2).use { h ->
            // Cells start 100 ms apart and last 900 ms: 1700 ms in all. At 680 ms the first cells are
            // well in, and the last cell (from 800 ms) has not started.
            val frame = h.seekSegment(h.valueStateIndex(0, 0), 0.4f)
            assertTrue(frame.cell(0, 0) > frame.cell(0, 1) && frame.cell(0, 1) > frame.cell(1, 0), "earlier cells are further in")
            assertEquals(0, frame.cell(2, 2), "the last cell waits")
        }
    }

    @Test
    fun `perBeat rests with only the rows delivered so far`() {
        harness("""{ "kind": "enter", "beat": 1, "effect": "dissolve", "by": "row", "perBeat": true, "durationMs": 1000, "curve": "linear" }""", beats = 5).use { h ->
            assertLevels(listOf(full, none, none), h.jumpAndSettle(Storyboard.Index(0, 1)).rows(), "beat 1: the first row")
            assertLevels(listOf(full, full, none), h.jumpAndSettle(Storyboard.Index(0, 2)).rows(), "beat 2: two rows")
            assertLevels(listOf(full, part, none), h.seekSegment(h.valueStateIndex(0, 1), 0.5f).rows(), "stepping to beat 2 fades row 1 only")
            assertLevels(listOf(full, none, none), h.jumpAndSettle(Storyboard.Index(0, 1)).rows(), "back on beat 1, row 1 is gone again")
            assertLevels(listOf(full, full, full), h.jumpAndSettle(Storyboard.Index(0, 4)).rows(), "nothing is left for beat 4")
        }
    }

    @Test
    fun `an exit by row takes the last row first`() {
        harness("""{ "kind": "exit", "beat": 1, "effect": "dissolve", "by": "row", "durationMs": 1000, "curve": "linear" }""", beats = 2).use { h ->
            assertLevels(listOf(full, full, full), h.jumpAndSettle(Storyboard.Index(0, 0)).rows(), "whole before the exit")
            assertLevels(listOf(full, part, none), h.seekSegment(h.valueStateIndex(0, 0), 0.5f).rows(), "row 2 gone, row 1 leaving")
            assertLevels(listOf(none, none, none), h.jumpAndSettle(Storyboard.Index(0, 1)).rows(), "gone after the exit")
        }
    }

    @Test
    fun `a change shows its new cells from the moment it starts, not when the step settles`() {
        // No header rows at first, so nothing is filled; the change makes every row a header row.
        harness("""{ "kind": "change", "beat": 1, "durationMs": 1000, "set": { "table": { "headerRows": 3 } } }""", beats = 2, headerRows = 0).use { h ->
            assertLevels(listOf(none, none, none), h.jumpAndSettle(Storyboard.Index(0, 0)).rows(), "no fill before the change")
            assertLevels(listOf(full, full, full), h.seekSegment(h.valueStateIndex(0, 0), 0.5f).rows(), "the new cells while the change plays")
            assertLevels(listOf(full, full, full), h.jumpAndSettle(Storyboard.Index(0, 1)).rows(), "the new cells at rest")
        }
    }

    @Test
    fun `a whole entrance after an exit by row brings the table back while it plays`() {
        val builds = """
            { "kind": "exit", "beat": 1, "effect": "dissolve", "by": "row", "durationMs": 500, "curve": "linear" },
            { "kind": "enter", "beat": 1, "effect": "dissolve", "durationMs": 1000, "curve": "linear" }
        """
        harness(builds, beats = 2).use { h ->
            // The exit plays 0..1500 ms, then the entrance 1500..2500 ms.
            val late = h.seekSegment(h.valueStateIndex(0, 0), 0.9f).rows()
            assertTrue(late.all { it in 100..250 }, "every row fades back in with the entrance: $late")
            assertLevels(listOf(full, full, full), h.jumpAndSettle(Storyboard.Index(0, 1)).rows(), "whole at rest")
        }
    }

    @Test
    fun `a change and an entrance by row on one beat animate the new cells`() {
        // The change makes every row a header row, so the new cells are filled and the old ones are not.
        val builds = """
            { "kind": "change", "beat": 1, "durationMs": 100, "set": { "table": { "headerRows": 3 } } },
            { "kind": "enter", "beat": 1, "effect": "dissolve", "by": "row", "durationMs": 1000, "curve": "linear" }
        """
        harness(builds, beats = 2, headerRows = 0).use { h ->
            val late = h.seekSegment(h.valueStateIndex(0, 0), 0.9f).rows()
            assertTrue(late[0] in full, "the first row is in, with the new fill: $late")
            assertTrue(late.last() < late.first(), "the last row is still arriving: $late")
        }
    }

    @Test
    fun `perBeat holds back only the rows its entrance planned, not a row a later change adds`() {
        val json = """
            {
              "format": 1, "id": "table-rest", "title": "Table rest",
              "stage": { "width": 480, "height": 270 },
              "themes": { "t": { "colors": { "background": "#000000", "foreground": "#000000", "surface": "#FF0000", "border": "#000000" } } },
              "defaultTheme": "t",
              "slides": [{
                "id": "s", "beats": [{}, {}, {}, {}, {}],
                "nodes": [{
                  "id": "t", "frame": { "x": 0, "y": 0, "w": 480, "h": 270 },
                  "table": { "rows": [[""], [""], [""]], "headerRows": 4 },
                  "builds": [
                    { "kind": "enter", "beat": 1, "effect": "dissolve", "by": "row", "perBeat": true, "durationMs": 300, "curve": "linear" },
                    { "kind": "change", "beat": 2, "durationMs": 100, "set": { "table": { "rows": [[""], [""], [""], [""]] } } }
                  ]
                }]
              }]
            }
        """.trimIndent()
        // Four rows of 67.5 units each once the change adds the last one.
        fun RenderedFrame.fourRows() = List(4) { r ->
            var sum = 0
            var n = 0
            for (y in (r * 67.5 + 10).toInt() until (r * 67.5 + 57).toInt()) for (x in 40 until 440) {
                sum += pixelRgba(x, y)[0]
                n++
            }
            sum / n
        }
        DocumentStageHarness(assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(json)).document).use { h ->
            val two = h.jumpAndSettle(Storyboard.Index(0, 2)).fourRows()
            assertLevels(listOf(full, full, none, full), two, "beat 2: the third planned row waits, the added row shows")
            val three = h.jumpAndSettle(Storyboard.Index(0, 3)).fourRows()
            assertLevels(listOf(full, full, full, full), three, "beat 3: every row shows")
        }
    }
}
