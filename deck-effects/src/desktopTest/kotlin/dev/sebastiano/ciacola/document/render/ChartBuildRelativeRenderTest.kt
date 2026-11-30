package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Chart piece builds work on the chart as it is when they play, changes included (#71 review): a
 * `perBeat` enter keeps changes made between its beats, and an exit takes away the series a change
 * just added or no longer has the ones it removed.
 */
class ChartBuildRelativeRenderTest {

    private fun series(red: Int, green: Int?, blue: Int?) = listOfNotNull(
        """{ "name": "r", "values": [$red, $red] }""",
        green?.let { """{ "name": "g", "values": [$it, $it] }""" },
        blue?.let { """{ "name": "b", "values": [$it, $it] }""" },
    ).joinToString(", ")

    private fun harness(chartSeries: String, builds: List<String>, beats: Int) = DocumentStageHarness(
        assertIs<DeckDecodeResult.Success>(
            DeckDocumentCodec.decode(
                """
                {
                  "format": 1, "id": "chart-relative", "title": "Chart relative",
                  "stage": { "width": 480, "height": 270 },
                  "themes": { "t": { "colors": { "background": "#000000", "foreground": "#000000" } } },
                  "defaultTheme": "t",
                  "slides": [{
                    "id": "s", "beats": [${List(beats) { "{}" }.joinToString(", ")}],
                    "nodes": [{
                      "id": "c", "frame": { "x": 0, "y": 0, "w": 480, "h": 270 },
                      "chart": { "type": "bar", "categories": ["A", "B"], "colors": ["#FF0000", "#00FF00", "#0000FF"], "series": [$chartSeries] },
                      "builds": [${builds.joinToString(", ")}]
                    }]
                  }]
                }
                """.trimIndent(),
            ),
        ).document,
    )

    /** Pixels of the red, green and blue series. */
    private fun RenderedFrame.rgb(): Triple<Int, Int, Int> {
        var r = 0
        var g = 0
        var b = 0
        for (y in 0 until height) for (x in 0 until width) {
            val p = pixelRgba(x, y)
            if (p[0] > 160 && p[1] < 80 && p[2] < 80) r++
            if (p[1] > 160 && p[0] < 80 && p[2] < 80) g++
            if (p[2] > 160 && p[0] < 80 && p[1] < 80) b++
        }
        return Triple(r, g, b)
    }

    private fun DocumentStageHarness.at(fromBeat: Int, fraction: Float) = seekSegment(valueStateIndex(0, fromBeat), fraction).rgb()

    private fun near(a: Int, b: Int) = abs(a - b) <= maxOf(a, b) / 50

    private val change = """{ "kind": "change", "beat": %d, "durationMs": 1000, "curve": "linear", "set": { "chart": { "series": [%s] } } }"""

    @Test
    fun `a perBeat enter keeps a change made between its beats`() {
        val enter = """{ "kind": "enter", "beat": 1, "effect": "fadeMove", "by": "series", "perBeat": true, "durationMs": 1000, "curve": "linear" }"""
        harness(series(10, 20, 20), listOf(enter, change.format(2, series(20, 20, 20))), beats = 5).use { h ->
            val (red10, _, _) = h.jumpAndSettle(Storyboard.Index(0, 1)).rgb()
            val (red20, green, blue0) = h.jumpAndSettle(Storyboard.Index(0, 2)).rgb()
            assertTrue(red20 > red10 && green > 0 && blue0 == 0, "beat 2 rests changed, without blue: $red20, $green, $blue0")
            val (_, _, blue) = h.jumpAndSettle(Storyboard.Index(0, 3)).rgb()
            assertTrue(blue > 0, "beat 3 adds blue")
            // Beat 2: green 0..1000 ms, then the change 1000..2000 ms; blue waits throughout.
            val (r2, _, b2) = h.at(1, 0.75f)
            assertTrue(r2 in (red10 + 1) until red20 && b2 == 0, "the change animates, blue still hidden: $r2, $b2")
            // Beat 3 delivers blue over the changed chart.
            val (r3, _, b3) = h.at(2, 0.5f)
            assertTrue(near(r3, red20) && b3 in 1 until blue, "red stays changed while blue arrives: $r3/$red20, $b3/$blue")
        }
    }

    @Test
    fun `an exit takes away a series a change added just before it`() {
        val exit = """{ "kind": "exit", "beat": 1, "effect": "fadeMove", "by": "series", "durationMs": 1000, "curve": "linear" }"""
        harness(series(10, 20, null), listOf(change.format(1, series(10, 20, 20)), exit), beats = 2).use { h ->
            // Change 0..1000 ms; exit blue 1000..2000, green 2000..3000, red 3000..4000, axes 4000..5000.
            val (red, green, blue) = h.at(0, 0.2f)
            assertTrue(red > 0 && green > 0 && blue > 0, "the change added blue: $red, $green, $blue")
            val (r, g, b) = h.at(0, 0.3f)
            assertTrue(b in 1 until blue && near(g, green) && near(r, red), "blue leaves first: $r, $g, $b")
        }
    }

    @Test
    fun `an exit after a change that removed a series takes away only what is left`() {
        val exit = """{ "kind": "exit", "beat": 1, "effect": "fadeMove", "by": "series", "durationMs": 1000, "curve": "linear" }"""
        harness(series(10, 20, null), listOf(change.format(1, series(10, null, null)), exit), beats = 2).use { h ->
            // Change 0..1000 ms; exit red 1000..2000, axes 2000..3000.
            val (red, green, _) = h.at(0, 1f / 3f)
            assertTrue(red > 0 && green == 0, "the change removed green: $red, $green")
            val (r, _, _) = h.at(0, 0.5f)
            assertTrue(r in 1 until red, "red leaves at once: $r/$red")
        }
    }

    @Test
    fun `a reversed perBeat enter delivers the last series first and keeps the order`() {
        val enter = """{ "kind": "enter", "beat": 1, "effect": "fadeMove", "by": "series", "perBeat": true, "stagger": { "reverse": true }, "durationMs": 1000 }"""
        harness(series(10, 20, 20), listOf(enter), beats = 5).use { h ->
            val (r1, g1, b1) = h.jumpAndSettle(Storyboard.Index(0, 1)).rgb()
            assertTrue(b1 > 0 && r1 == 0 && g1 == 0, "beat 1: blue only ($r1, $g1, $b1)")
            val (r2, g2, b2) = h.jumpAndSettle(Storyboard.Index(0, 2)).rgb()
            assertTrue(b2 > 0 && g2 > 0 && r2 == 0, "beat 2: blue and green ($r2, $g2, $b2)")
            val (r3, _, _) = h.jumpAndSettle(Storyboard.Index(0, 3)).rgb()
            assertTrue(r3 > 0, "beat 3: red too")
        }
    }
}
