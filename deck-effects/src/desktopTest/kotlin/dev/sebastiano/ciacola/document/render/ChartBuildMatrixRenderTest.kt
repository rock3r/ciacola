package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.SegmentPlanner
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Enter, change and exit builds on one chart, whole or in pieces and in different `by` units, follow
 * one another on a beat (#71 review): a finished exit hides the chart until the next enter starts,
 * and every partial delivery masks marks in its own unit.
 */
class ChartBuildMatrixRenderTest {

    private fun build(kind: String, by: String? = null, beat: Int = 1, effect: String = "fadeMove", extra: String = "") =
        """{ "kind": "$kind", "beat": $beat, "effect": "$effect"${by?.let { ", \"by\": \"$it\"" } ?: ""}, "durationMs": 1000, "curve": "linear"$extra }"""

    private fun harness(builds: List<String>, beats: Int = 2, threeSeries: Boolean = false, reducedMotion: Boolean = false) = DocumentStageHarness(
        assertIs<DeckDecodeResult.Success>(
            DeckDocumentCodec.decode(
                """
                {
                  "format": 1, "id": "chart-matrix", "title": "Chart matrix",
                  "stage": { "width": 480, "height": 270 },
                  "themes": { "t": { "colors": { "background": "#000000", "foreground": "#000000" } } },
                  "defaultTheme": "t",
                  "slides": [{
                    "id": "s", "beats": [${List(beats) { "{}" }.joinToString(", ")}],
                    "nodes": [{
                      "id": "c", "frame": { "x": 0, "y": 0, "w": 480, "h": 270 },
                      "chart": {
                        "type": "bar", "categories": ["A", "B"], "colors": ["#FF0000", "#00FF00", "#0000FF"],
                        "series": [{ "name": "r", "values": [10, 10] }, { "name": "g", "values": [20, 20] }${if (threeSeries) """, { "name": "b", "values": [20, 20] }""" else ""}]
                      },
                      "builds": [${builds.joinToString(", ")}]
                    }]
                  }]
                }
                """.trimIndent(),
            ),
        ).document,
        initialConfig = DocumentRenderConfig(baseDensity = 1f, fontsDir = bundledFontsDirPath(), reducedMotion = reducedMotion),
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

    private fun DocumentStageHarness.at(ms: Int, totalMs: Int, fromBeat: Int = 0) =
        seekSegment(valueStateIndex(0, fromBeat), ms.toFloat() / totalMs).rgb()

    private fun DocumentStageHarness.backAt(ms: Int, totalMs: Int, restBeat: Int) =
        jumpAndSettle(Storyboard.Index(0, restBeat)).let { advanceAndCaptureAt(AdvanceDirection.Backward, ms.toFloat() / totalMs, stepMs = 20L).first.rgb() }

    private fun near(a: Int, b: Int) = abs(a - b) <= maxOf(a, b) / 50

    private val none = Triple(0, 0, 0)

    /** The chart appears on beat 1; [builds] (on beat 2) then play in the segment from beat 1. */
    private fun shownThen(vararg builds: String, reducedMotion: Boolean = false) =
        harness(listOf(build("enter", effect = "appear")) + builds, beats = 3, reducedMotion = reducedMotion)

    @Test
    fun `a piecewise exit yields to a piecewise enter after it`() {
        // Exit green 0..1000, red 1000..2000, axes 2000..3000; enter axes 3000..4000, red 4000..5000, green 5000..6000.
        shownThen(build("exit", "series", beat = 2), build("enter", "series", beat = 2)).use { h ->
            val total = 6000
            val (red, green, _) = h.at(0, total, fromBeat = 1)
            assertEquals(none, h.at(2500, total, fromBeat = 1), "hidden between the exit and the enter")
            assertEquals(none, h.at(3500, total, fromBeat = 1), "the enter's axes come first")
            val (r, g, _) = h.at(4500, total, fromBeat = 1)
            assertTrue(r in 1 until red && g == 0, "red comes back first: $r/$red, $g")
            val (r2, g2, _) = h.at(5500, total, fromBeat = 1)
            assertTrue(near(r2, red) && g2 in 1 until green, "then green: $r2, $g2")
            val (rb, gb, _) = h.backAt(4500, total, restBeat = 2)
            assertTrue(rb in 1 until red && gb == 0, "stepping back: $rb, $gb")
            val (rr, gr, _) = h.jumpAndSettle(Storyboard.Index(0, 2)).rgb()
            assertTrue(near(rr, red) && near(gr, green), "back in full at rest: $rr, $gr")
        }
    }

    @Test
    fun `with reduced motion an exit then an enter still hide and bring back the chart`() {
        shownThen(build("exit", "series", beat = 2), build("enter", "set", beat = 2), reducedMotion = true).use { h ->
            // Reduced motion fades the exit out and the enter in together (150 ms each).
            val plan = SegmentPlanner.planSegment(h.store.document, "s", 2, reducedMotion = true)
            assertTrue(plan.tracks.all { it.pieces == null }, "reduced motion plays them on the whole chart")
            assertEquals(none, h.at(plan.segmentMs / 2, plan.segmentMs, fromBeat = 1), "hidden half-way")
            val (r, g, _) = h.jumpAndSettle(Storyboard.Index(0, 2)).rgb()
            assertTrue(r > 0 && g > 0, "back at rest: $r, $g")
        }
    }

    @Test
    fun `a change while hidden shows when a set-by-set enter brings the chart back`() {
        val change = """{ "kind": "change", "beat": 2, "durationMs": 1000, "curve": "linear", "set": { "chart": { "series": [{ "name": "r", "values": [20, 20] }, { "name": "g", "values": [20, 20] }] } } }"""
        // Exit 0..3000; change 3000..4000 while hidden; enter by set: axes 4000..5000, A 5000..6000, B 6000..7000.
        shownThen(build("exit", "series", beat = 2), change, build("enter", "set", beat = 2)).use { h ->
            val total = 7000
            assertEquals(none, h.at(3500, total, fromBeat = 1), "hidden through the change")
            val (r, g, _) = h.at(5500, total, fromBeat = 1)
            assertTrue(r > 0 && g > 0, "category A comes back: $r, $g")
            val (r2, g2, _) = h.at(6990, total, fromBeat = 1)
            assertTrue(near(r2, g2), "red comes back at its changed height: $r2, $g2")
        }
    }

    @Test
    fun `a whole exit yields to a piecewise enter after it`() {
        // Exit 0..1000; enter axes 1000..2000, red 2000..3000, green 3000..4000.
        shownThen(build("exit", beat = 2, effect = "dissolve"), build("enter", "series", beat = 2)).use { h ->
            val total = 4000
            val (red, _, _) = h.at(0, total, fromBeat = 1)
            assertEquals(none, h.at(1500, total, fromBeat = 1), "hidden after the exit")
            val (r, g, _) = h.at(2500, total, fromBeat = 1)
            assertTrue(r in 1 until red && g == 0, "red comes back first: $r/$red, $g")
        }
    }

    @Test
    fun `a piecewise exit yields to a whole enter after it`() {
        // Exit 0..3000; enter 3000..4000.
        shownThen(build("exit", "series", beat = 2), build("enter", beat = 2)).use { h ->
            val total = 4000
            assertEquals(none, h.at(2900, total, fromBeat = 1), "hidden after the exit")
            val (r, g, _) = h.at(3990, total, fromBeat = 1)
            assertTrue(r > 0 && g > 0, "the enter brings the whole chart back: $r, $g")
        }
    }

    @Test
    fun `a partial perBeat enter masks its series while a set-by-set exit runs`() {
        val enter = build("enter", "series", extra = """, "perBeat": true""")
        val exit = build("exit", "set", beat = 2)
        harness(listOf(enter, exit), beats = 4, threeSeries = true).use { h ->
            val (_, green, blue) = h.jumpAndSettle(Storyboard.Index(0, 2)).rgb()
            assertTrue(green == 0 && blue == 0, "beat 1 rests on red only")
            // Beat 2: green 0..1000; exit B 1000..2000, A 2000..3000, axes 3000..4000.
            val total = 4000
            val (r, g, b) = h.at(1500, total, fromBeat = 1)
            assertTrue(r > 0 && g > 0 && b == 0, "blue stays hidden while category B leaves: $r, $g, $b")
            val (rb, gb, bb) = h.backAt(1500, total, restBeat = 2)
            assertTrue(rb > 0 && gb > 0 && bb == 0, "and stepping back: $rb, $gb, $bb")
        }
    }

    @Test
    fun `a series-by-series enter then a set-by-set exit on one beat`() {
        // Enter 0..3000; exit B 3000..4000, A 4000..5000, axes 5000..6000.
        harness(listOf(build("enter", "series"), build("exit", "set"))).use { h ->
            val total = 6000
            val (red, green, _) = h.at(3000, total)
            val (r, g, _) = h.at(3500, total)
            assertTrue(r in (red / 2 + 1) until red && g in (green / 2 + 1) until green, "category B shrinks, A stays: $r/$red, $g/$green")
            val (r2, g2, _) = h.at(4500, total)
            assertTrue(r2 in 1 until red / 2 + 2 && g2 in 1 until green / 2 + 2, "then A: $r2, $g2")
            assertEquals(none, h.at(5500, total), "then the axes")
        }
    }

    @Test
    fun `a whole exit yields to a whole enter after it`() {
        // Exit 0..1000; enter 1000..2000 (the bars grow in while the node is shown).
        shownThen(build("exit", beat = 2, effect = "dissolve"), build("enter", beat = 2, effect = "appear")).use { h ->
            val total = 2000
            val (red, green, _) = h.at(0, total, fromBeat = 1)
            assertTrue(red > 0 && green > 0, "shown before the exit: $red, $green")
            val (r, g, _) = h.at(1700, total, fromBeat = 1)
            assertTrue(r > 0 && g > 0, "the enter brings it back: $r, $g")
        }
    }

    @Test
    fun `at rest the last enter or exit on a beat decides, in list order`() {
        val enter = dev.sebastiano.ciacola.document.Build.Enter(beat = 2, effect = "appear")
        val exit = dev.sebastiano.ciacola.document.Build.Exit(beat = 2, effect = "dissolve")
        assertTrue(!DocumentMotionEvaluator.isHiddenAtBeat(listOf(exit, enter), 2), "an exit then an enter: shown")
        assertTrue(DocumentMotionEvaluator.isHiddenAtBeat(listOf(enter, exit), 2), "an enter then an exit: hidden")
        assertTrue(DocumentMotionEvaluator.isHiddenAtBeat(listOf(exit, enter), 1), "before the first enter: hidden")
        assertTrue(!DocumentMotionEvaluator.isHiddenAtBeat(listOf(dev.sebastiano.ciacola.document.Build.Exit(beat = 3, effect = "dissolve")), 2), "before an exit: shown")
    }
}
