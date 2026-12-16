package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Table pieces take their effect bounds from the table as it is after earlier `change` builds
 * (#166), as the whole node does. A `rise` travels a distance in em of the table's height, so after
 * a change that resizes the table, each piece must travel the distance for the new size. A `moveIn`
 * clears the stage from where the table is, so after a change that moves the table, each piece must
 * start from the new place.
 *
 * Each test renders two decks and compares them at the same moments: one where a change on beat 1
 * resizes or moves the table, and one where the table is authored with that frame. Both decks have
 * the same builds, so they must draw the same pixels. The table is 2 by 2 header cells (red) on a
 * black stage.
 */
class TablePieceBoundsTest {

    private fun deck(frame: String, changeFrame: String, entrance: String): DocumentStageHarness {
        val json = """
            {
              "format": 1, "id": "table-bounds", "title": "Table bounds",
              "stage": { "width": 480, "height": 270 },
              "themes": { "t": { "colors": { "background": "#000000", "foreground": "#000000", "surface": "#FF0000", "border": "#000000" } } },
              "defaultTheme": "t",
              "slides": [{
                "id": "s", "beats": [{}, {}, {}, {}, {}, {}],
                "nodes": [{
                  "id": "t", "frame": $frame,
                  "table": { "rows": [["", ""], ["", ""]], "headerRows": 2 },
                  "builds": [
                    { "kind": "change", "beat": 1, "durationMs": 300, "set": { "frame": $changeFrame } },
                    $entrance
                  ]
                }]
              }]
            }
        """.trimIndent()
        return DocumentStageHarness(assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(json)).document)
    }

    /** For each pixel row, the number of red pixels: where every piece is, at one moment. */
    private fun RenderedFrame.redRows(): List<Int> = List(height) { y ->
        (0 until width).count { x -> pixelRgba(x, y)[0] > 128 }
    }

    private val fractions = listOf(0.2f, 0.4f, 0.6f)

    /** The red rows of [h] at [fractions] of the steps from beat 2 to beat 3 and from beat 3 to beat 4. */
    private fun samples(h: DocumentStageHarness): List<List<Int>> = (2..3).flatMap { fromBeat ->
        val segment = h.valueStateIndex(0, fromBeat)
        fractions.map { h.seekSegment(segment, it).redRows() }
    }

    private fun check(name: String, from: String, to: String, entrance: String) {
        val changed = deck(from, to, entrance).use { samples(it) }
        val authored = deck(to, to, entrance).use { samples(it) }
        // In the reference deck, the first piece must be on stage and in motion during the first
        // step, or the comparison proves nothing. (With two rows or columns, nothing moves in the
        // second step.)
        val firstStep = authored.take(fractions.size)
        assertTrue(firstStep.all { rows -> rows.sum() > 0 } && firstStep.distinct().size == firstStep.size, "$name: the pieces do not move")
        for ((i, pair) in changed.zip(authored).withIndex()) {
            assertEquals(pair.second, pair.first, "$name: sample $i differs from the table authored at its new frame")
        }
    }

    private val tall = """{ "x": 0, "y": 0, "w": 480, "h": 270 }"""
    private val short = """{ "x": 0, "y": 90, "w": 480, "h": 90 }"""

    private fun rise(by: String) =
        """{ "kind": "enter", "beat": 2, "effect": "rise", "by": "$by", "perBeat": true, "durationMs": 600, "curve": "linear" }"""

    @Test
    fun `a rise by row after a change that resizes the table travels for the new size`() =
        check("rise by row, resized", tall, short, rise("row"))

    @Test
    fun `a rise by column after a change that resizes the table travels for the new size`() =
        check("rise by column, resized", tall, short, rise("column"))

    @Test
    fun `a rise by cell after a change that resizes the table travels for the new size`() =
        check("rise by cell, resized", tall, short, rise("cell"))

    // A rise travels the same distance wherever the table is, so the move cases for rise also
    // resize the table: the move alone could not show the old bounds.
    private val movedShort = """{ "x": 120, "y": 150, "w": 240, "h": 90 }"""

    @Test
    fun `a rise by row after a change that moves and resizes the table travels for the new frame`() =
        check("rise by row, moved", tall, movedShort, rise("row"))

    @Test
    fun `a rise by column after a change that moves and resizes the table travels for the new frame`() =
        check("rise by column, moved", tall, movedShort, rise("column"))

    @Test
    fun `a rise by cell after a change that moves and resizes the table travels for the new frame`() =
        check("rise by cell, moved", tall, movedShort, rise("cell"))

    // The moved table reaches past the right edge of the stage, so a piece that enters from the
    // left must clear the stage from the table's new right edge.
    private val left = """{ "x": 0, "y": 60, "w": 300, "h": 150 }"""
    private val right = """{ "x": 300, "y": 60, "w": 300, "h": 150 }"""

    private fun moveIn(by: String) =
        """{ "kind": "enter", "beat": 2, "effect": "moveIn", "direction": "leftToRight", "by": "$by", "perBeat": true, "durationMs": 600, "curve": "linear" }"""

    @Test
    fun `a moveIn by row after a change that moves the table starts from the new place`() =
        check("moveIn by row, moved", left, right, moveIn("row"))

    @Test
    fun `a moveIn by column after a change that moves the table starts from the new place`() =
        check("moveIn by column, moved", left, right, moveIn("column"))

    @Test
    fun `a moveIn by cell after a change that moves the table starts from the new place`() =
        check("moveIn by cell, moved", left, right, moveIn("cell"))
}
