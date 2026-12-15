package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Every way two table tracks hand over (#166): entrance then exit, entrance then change, change
 * then exit, and an exit that interrupts a `perBeat` entrance by row and as a whole. Each case is
 * checked at the start, in the middle and at rest of the step, and again going backward.
 *
 * The table is three rows of one cell, all header cells, so a cell on stage is filled with the
 * header colour (red, or green after a change) and a hidden cell is black.
 */
class TableTrackHandoverTest {

    private fun harness(builds: String, beats: Int): DocumentStageHarness {
        val json = """
            {
              "format": 1, "id": "table-handover", "title": "Table handover",
              "stage": { "width": 480, "height": 270 },
              "themes": { "t": { "colors": { "background": "#000000", "foreground": "#000000", "surface": "#FF0000", "border": "#000000" } } },
              "defaultTheme": "t",
              "slides": [{
                "id": "s", "beats": [${List(beats) { "{}" }.joinToString()}],
                "nodes": [{
                  "id": "t", "frame": { "x": 0, "y": 0, "w": 480, "h": 270 },
                  "table": { "rows": [[""], [""], [""]], "headerRows": 3 },
                  "builds": [$builds]
                }]
              }]
            }
        """.trimIndent()
        return DocumentStageHarness(assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(json)).document)
    }

    /** The brightest channel (red or green, 0..255) in the middle of each row. */
    private fun RenderedFrame.rows(): List<Int> = List(3) { r ->
        var sum = 0
        var n = 0
        for (y in r * 90 + 15 until r * 90 + 75) for (x in 40 until 440) {
            val p = pixelRgba(x, y)
            sum += maxOf(p[0], p[1])
            n++
        }
        sum / n
    }

    private val on = 245..255
    private val off = 0..10
    private val some = 11..244

    private fun expect(expected: List<IntRange>, actual: List<Int>, message: String) {
        assertTrue(expected.zip(actual).all { (range, v) -> v in range }, "$message: $actual")
    }

    /**
     * Checks the step from [fromBeat] to `fromBeat + 1` forward at [start], [middle] (fractions
     * 0.02 and 0.5 of the segment), just after the second track starts ([handover]) and at rest,
     * then plays it backward and checks the middle and the rest it returns to.
     */
    private fun check(
        name: String,
        builds: String,
        beats: Int,
        fromBeat: Int,
        before: List<IntRange>,
        start: List<IntRange>,
        middle: List<IntRange>,
        rest: List<IntRange>,
        handover: Pair<Float, List<IntRange>>? = null,
    ) = harness(builds, beats).use { h ->
        expect(before, h.jumpAndSettle(Storyboard.Index(0, fromBeat)).rows(), "$name: at rest before the step")
        val segment = h.valueStateIndex(0, fromBeat)
        expect(start, h.seekSegment(segment, 0.02f).rows(), "$name: start")
        expect(middle, h.seekSegment(segment, 0.5f).rows(), "$name: middle")
        handover?.let { (fraction, expected) -> expect(expected, h.seekSegment(segment, fraction).rows(), "$name: just after the handover") }
        expect(rest, h.jumpAndSettle(Storyboard.Index(0, fromBeat + 1)).rows(), "$name: at rest after the step")
        val (backMiddle, _) = h.advanceAndCaptureAt(AdvanceDirection.Backward, 0.5f)
        expect(middle, backMiddle.rows(), "$name: middle, going backward")
        expect(before, h.renderCurrent().rows(), "$name: at rest after going backward")
    }

    @Test
    fun `entrance by row, then an exit by row on the next beat`() = check(
        name = "entrance then exit",
        builds = """
            { "kind": "enter", "beat": 1, "effect": "dissolve", "by": "row", "durationMs": 600, "curve": "linear" },
            { "kind": "exit", "beat": 2, "effect": "dissolve", "by": "row", "durationMs": 600, "curve": "linear" }
        """,
        beats = 3,
        fromBeat = 1,
        before = listOf(on, on, on),
        start = listOf(on, on, some),
        middle = listOf(on, some, off),
        rest = listOf(off, off, off),
    )

    @Test
    fun `entrance by row, then a change on the next beat`() = check(
        name = "entrance then change",
        builds = """
            { "kind": "enter", "beat": 1, "effect": "dissolve", "by": "row", "durationMs": 600, "curve": "linear" },
            { "kind": "change", "beat": 2, "durationMs": 600, "curve": "linear", "set": { "table": { "headerRows": 1 } } }
        """,
        beats = 3,
        fromBeat = 1,
        before = listOf(on, on, on),
        start = listOf(on, off, off),
        middle = listOf(on, off, off),
        rest = listOf(on, off, off),
    )

    @Test
    fun `a change, then an exit by row on the next beat`() = check(
        name = "change then exit",
        builds = """
            { "kind": "change", "beat": 1, "durationMs": 300, "set": { "table": { "headerFill": "#00FF00" } } },
            { "kind": "exit", "beat": 2, "effect": "dissolve", "by": "row", "durationMs": 600, "curve": "linear" }
        """,
        beats = 3,
        fromBeat = 1,
        before = listOf(on, on, on),
        start = listOf(on, on, some),
        middle = listOf(on, some, off),
        rest = listOf(off, off, off),
    )

    @Test
    fun `an exit by row that interrupts a perBeat entrance keeps the undelivered row hidden`() = check(
        // The entrance delivers row 2 on beat 2, then the exit plays. Row 3 never arrived.
        name = "exit by row interrupts perBeat",
        builds = """
            { "kind": "enter", "beat": 1, "effect": "dissolve", "by": "row", "perBeat": true, "durationMs": 300, "curve": "linear" },
            { "kind": "exit", "beat": 2, "effect": "dissolve", "by": "row", "durationMs": 600, "curve": "linear" }
        """,
        beats = 5,
        fromBeat = 1,
        before = listOf(on, off, off),
        start = listOf(on, some, off),
        middle = listOf(on, some, off),
        rest = listOf(off, off, off),
        // The step plays 0..300 ms and the exit 300..900 ms: 0.34 is 6 ms into the exit.
        handover = 0.34f to listOf(on, on, off),
    )

    @Test
    fun `a whole exit that interrupts a perBeat entrance keeps the undelivered row hidden`() = check(
        // As above, with an exit that fades the whole table: row 3 does not fade in with it.
        name = "whole exit interrupts perBeat",
        builds = """
            { "kind": "enter", "beat": 1, "effect": "dissolve", "by": "row", "perBeat": true, "durationMs": 300, "curve": "linear" },
            { "kind": "exit", "beat": 2, "effect": "dissolve", "durationMs": 600, "curve": "linear" }
        """,
        beats = 5,
        fromBeat = 1,
        before = listOf(on, off, off),
        start = listOf(on, some, off),
        middle = listOf(some, some, off),
        rest = listOf(off, off, off),
        handover = 0.34f to listOf(on, on, off),
    )
}
