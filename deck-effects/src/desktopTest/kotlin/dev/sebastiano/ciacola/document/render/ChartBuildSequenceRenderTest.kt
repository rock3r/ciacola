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
 * Whole and piecewise chart builds on one node share one sequencing rule: the chart shows the first
 * build still in progress, every earlier one complete, forwards and backwards (#71 review).
 */
class ChartBuildSequenceRenderTest {

    private val enterSeries = """{ "kind": "enter", "beat": 1, "effect": "fadeMove", "by": "series", "durationMs": 1000, "curve": "linear" }"""
    private val exitSeries = """{ "kind": "exit", "beat": 1, "effect": "fadeMove", "by": "series", "durationMs": 1000, "curve": "linear" }"""
    private val grow = """{ "kind": "change", "beat": 1, "durationMs": 1000, "curve": "linear", "set": { "chart": { "series": [{ "name": "r", "values": [20, 20] }, { "name": "g", "values": [20, 20] }] } } }"""

    private fun harness(builds: List<String>, beats: Int = 2) = DocumentStageHarness(
        assertIs<DeckDecodeResult.Success>(
            DeckDocumentCodec.decode(
                """
                {
                  "format": 1, "id": "chart-sequence", "title": "Chart sequence",
                  "stage": { "width": 480, "height": 270 },
                  "themes": { "t": { "colors": { "background": "#000000", "foreground": "#000000" } } },
                  "defaultTheme": "t",
                  "slides": [{
                    "id": "s", "beats": [${List(beats) { "{}" }.joinToString(", ")}],
                    "nodes": [{
                      "id": "c", "frame": { "x": 0, "y": 0, "w": 480, "h": 270 },
                      "chart": {
                        "type": "bar", "categories": ["A", "B"], "colors": ["#FF0000", "#00FF00"],
                        "series": [{ "name": "r", "values": [10, 10] }, { "name": "g", "values": [20, 20] }]
                      },
                      "builds": [${builds.joinToString(", ")}]
                    }]
                  }]
                }
                """.trimIndent(),
            ),
        ).document,
    )

    /** Pixels of the red series and of the green series. */
    private fun RenderedFrame.series(): Pair<Int, Int> {
        var red = 0
        var green = 0
        for (y in 0 until height) for (x in 0 until width) {
            val p = pixelRgba(x, y)
            if (p[0] > 160 && p[1] < 80 && p[2] < 80) red++
            if (p[1] > 160 && p[0] < 80 && p[2] < 80) green++
        }
        return red to green
    }

    private fun DocumentStageHarness.at(ms: Int, totalMs: Int, fromBeat: Int = 0) = seekSegment(valueStateIndex(0, fromBeat), ms.toFloat() / totalMs).series()

    private fun DocumentStageHarness.backAt(ms: Int, totalMs: Int, restBeat: Int) =
        jumpAndSettle(Storyboard.Index(0, restBeat)).let { advanceAndCaptureAt(AdvanceDirection.Backward, ms.toFloat() / totalMs, stepMs = 20L).first.series() }

    @Test
    fun `piecewise enter, change and piecewise exit on one beat each play in turn`() {
        // Enter axes 0..1000, red 1000..2000, green 2000..3000; change 3000..4000;
        // exit green 4000..5000, red 5000..6000, axes 6000..7000.
        harness(listOf(enterSeries, grow, exitSeries)).use { h ->
            val total = 7000
            val (red10, green20) = h.at(3000, total)
            val (red20, _) = h.at(3990, total)
            assertTrue(red10 > 0 && green20 > 0 && red20 > red10, "rest points: $red10, $green20, $red20")
            val (r1, g1) = h.at(1500, total)
            assertTrue(r1 in 1 until red10 && g1 == 0, "red enters first: $r1, $g1")
            val (r2, _) = h.at(3500, total)
            assertTrue(r2 in (red10 + 1) until red20, "red grows with the change: $r2")
            val (r3, g3) = h.at(4500, total)
            assertTrue(g3 in 1 until green20 && r3 >= red20 * 0.98, "green leaves first: $r3, $g3")
            val (r4, g4) = h.at(5500, total)
            assertTrue(r4 in 1 until red20 && g4 == 0, "then red: $r4, $g4")
            assertEquals(0 to 0, h.at(6500, total), "then the axes")
            val (rb, gb) = h.backAt(4500, total, restBeat = 1)
            assertTrue(gb in 1 until green20 && rb >= red20 * 0.98, "stepping back brings green back: $rb, $gb")
        }
    }

    @Test
    fun `a whole enter yields to a piecewise exit`() {
        val enter = """{ "kind": "enter", "beat": 1, "effect": "dissolve", "durationMs": 1000, "curve": "linear" }"""
        harness(listOf(enter, exitSeries)).use { h ->
            val total = 4000
            val (red, green) = h.at(1000, total)
            assertTrue(red > 0 && green > 0, "entered: $red, $green")
            val (r, g) = h.at(1500, total)
            assertTrue(g in 1 until green && r >= red * 0.98, "green leaves first: $r, $g")
            val (rb, gb) = h.backAt(1500, total, restBeat = 1)
            assertTrue(gb in 1 until green && rb >= red * 0.98, "and comes back first stepping back: $rb, $gb")
        }
    }

    @Test
    fun `a piecewise enter yields to a whole exit`() {
        val exit = """{ "kind": "exit", "beat": 1, "effect": "dissolve", "durationMs": 1000, "curve": "linear" }"""
        harness(listOf(enterSeries, exit)).use { h ->
            val total = 4000
            val (red, green) = h.at(3000, total)
            assertTrue(red > 0 && green > 0, "entered: $red, $green")
            val (r, g) = h.at(1500, total)
            assertTrue(r in 1 until red && g == 0, "red enters first: $r, $g")
            val (re, ge) = h.at(3050, total)
            assertTrue(re >= red * 0.98 && ge >= green * 0.98, "the exit starts from the whole chart: $re, $ge")
            val (rb, gb) = h.backAt(1500, total, restBeat = 1)
            assertTrue(rb in 1 until red && gb == 0, "stepping back through the enter: $rb, $gb")
        }
    }

    @Test
    fun `a perBeat enter, then a piecewise exit on a later beat`() {
        val enter = """{ "kind": "enter", "beat": 1, "effect": "fadeMove", "by": "series", "perBeat": true, "durationMs": 1000, "curve": "linear" }"""
        val exit = """{ "kind": "exit", "beat": 3, "effect": "fadeMove", "by": "series", "durationMs": 1000, "curve": "linear" }"""
        harness(listOf(enter, exit), beats = 5).use { h ->
            val (red1, green1) = h.jumpAndSettle(Storyboard.Index(0, 1)).series()
            assertTrue(red1 > 0 && green1 == 0, "beat 1 rests on red: $red1, $green1")
            val (red, green) = h.jumpAndSettle(Storyboard.Index(0, 2)).series()
            assertTrue(red == red1 && green > 0, "beat 2 adds green: $red, $green")
            // Exit green 0..1000, red 1000..2000, axes 2000..3000.
            val (r, g) = h.at(500, 3000, fromBeat = 2)
            assertTrue(g in 1 until green && r >= red * 0.98, "green leaves first: $r, $g")
            assertEquals(0 to 0, h.jumpAndSettle(Storyboard.Index(0, 3)).series(), "gone at rest on beat 3")
            val (rb, gb) = h.backAt(500, 3000, restBeat = 3)
            assertTrue(gb in 1 until green && rb >= red * 0.98, "stepping back brings green back: $rb, $gb")
        }
    }
}
