package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.RenderPurpose
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A chart ends every segment the way it rests on the beat (#71 review): the end of a live segment, a
 * settled jump, a cold seek and a still export agree for every combination of whole and piecewise
 * enter, change and exit builds, so the resting and the active resolution cannot drift apart.
 */
class ChartRestParityRenderTest {

    private class Scenario(val name: String, val builds: List<String>, val beats: Int)

    private fun build(kind: String, beat: Int, by: String? = null, effect: String = "fadeMove", extra: String = "") =
        """{ "kind": "$kind", "beat": $beat, "effect": "$effect"${by?.let { ", \"by\": \"$it\"" } ?: ""}, "durationMs": 400, "curve": "linear"$extra }"""

    private fun change(beat: Int, red: Int) =
        """{ "kind": "change", "beat": $beat, "durationMs": 400, "curve": "linear", "set": { "chart": { "series": [""" +
            """{ "name": "r", "values": [$red, $red] }, { "name": "g", "values": [20, 20] }, { "name": "b", "values": [20, 20] }] } } }"""

    private val appear = build("enter", 1, effect = "appear")
    private val perBeat = """, "perBeat": true"""

    private val scenarios = listOf(
        // The review's case: a perBeat enter, an exit and a whole re-entry on one beat.
        Scenario("perBeat enter, exit, whole enter", listOf(build("enter", 1, "series", extra = perBeat), build("exit", 1, "series"), build("enter", 1)), 4),
        Scenario("perBeat enter, exit, piecewise enter", listOf(build("enter", 1, "series", extra = perBeat), build("exit", 1, "set"), build("enter", 1, "set")), 4),
        Scenario("perBeat enter, set exit on beat 2", listOf(build("enter", 1, "series", extra = perBeat), build("exit", 2, "set")), 4),
        Scenario("perBeat enter, change between beats", listOf(build("enter", 1, "series", extra = perBeat), change(2, 10)), 5),
        Scenario("perBeat enter, whole enter", listOf(build("enter", 1, "series", extra = perBeat), build("enter", 2)), 4),
        Scenario("piecewise exit, piecewise enter", listOf(appear, build("exit", 2, "series"), build("enter", 2, "series")), 3),
        Scenario("exit, change, set enter", listOf(appear, build("exit", 2, "series"), change(2, 20), build("enter", 2, "set")), 3),
        Scenario("whole exit, piecewise enter", listOf(appear, build("exit", 2, effect = "dissolve"), build("enter", 2, "series")), 3),
        Scenario("piecewise exit, whole enter", listOf(appear, build("exit", 2, "series"), build("enter", 2)), 3),
        Scenario("whole exit, whole enter", listOf(appear, build("exit", 2, effect = "dissolve"), build("enter", 2, effect = "appear")), 3),
        Scenario("series enter, set exit", listOf(build("enter", 1, "series"), build("exit", 1, "set")), 3),
        Scenario("enter, change, exit", listOf(build("enter", 1, "series"), change(1, 20), build("exit", 1, "series")), 3),
        Scenario("reversed perBeat enter", listOf(build("enter", 1, "series", extra = """$perBeat, "stagger": { "reverse": true }""")), 5),
    )

    private fun document(scenario: Scenario, slideBefore: Boolean = false, otherEnters: Boolean = false): DeckDocument = assertIs<DeckDecodeResult.Success>(
        DeckDocumentCodec.decode(
            """
            {
              "format": 1, "id": "chart-parity", "title": "Chart parity",
              "stage": { "width": 480, "height": 270 },
              "themes": { "t": { "colors": { "background": "#000000", "foreground": "#000000" } } },
              "defaultTheme": "t",
              "slides": [${if (slideBefore) """{ "id": "before", "beats": [{}], "nodes": [] }, """ else ""}{
                "id": "s", "beats": [${List(scenario.beats) { "{}" }.joinToString(", ")}],
                "nodes": [{
                  "id": "c", "frame": { "x": 0, "y": 0, "w": 480, "h": 270 },
                  "chart": {
                    "type": "bar", "categories": ["A", "B"], "colors": ["#FF0000", "#00FF00", "#0000FF"],
                    "series": [{ "name": "r", "values": [10, 10] }, { "name": "g", "values": [20, 20] }, { "name": "b", "values": [20, 20] }]
                  },
                  "builds": [${scenario.builds.joinToString(", ")}]
                }, {
                  "id": "other", "frame": { "x": 0, "y": 0, "w": 100, "h": 40 }, "text": { "value": "Black on black" },
                  "builds": [${if (otherEnters) build("enter", 0, effect = "dissolve") else ""}]
                }]
              }]
            }
            """.trimIndent(),
        ),
    ).document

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

    private fun near(a: Triple<Int, Int, Int>, b: Triple<Int, Int, Int>): Boolean {
        fun close(x: Int, y: Int) = abs(x - y) <= maxOf(maxOf(x, y) / 50, 20)
        return close(a.first, b.first) && close(a.second, b.second) && close(a.third, b.third)
    }

    @Test
    fun `the review case keeps all three series after the re-entry at rest`() {
        DocumentStageHarness(document(scenarios.first())).use { h ->
            val (r, g, b) = h.jumpAndSettle(Storyboard.Index(0, 1)).rgb()
            assertTrue(r > 0 && g > 0 && b > 0, "every series is back at rest on beat 1: $r, $g, $b")
        }
    }

    @Test
    fun `a chart enters the first step with the change that a deleted step left there`() {
        val mismatches = mutableListOf<String>()
        for (by in listOf(null, "series")) {
            val scenario = Scenario("enter and change on the first step", listOf(build("enter", 0, by, effect = "dissolve"), change(0, 20)), beats = 1)
            // Only a slide after another one has an entrance to play.
            DocumentStageHarness(document(scenario, slideBefore = true)).use { h ->
                val end = h.seekSegment(h.entranceFromStateIndex(1), 0.9999f).rgb()
                val rest = h.jumpAndSettle(Storyboard.Index(1, 0)).rgb()
                assertTrue(rest.first > 0, "the chart shows at rest")
                if (!near(end, rest)) mismatches += "by $by: the entrance ends on $end, the step rests on $rest"
            }
        }
        assertTrue(mismatches.isEmpty(), mismatches.joinToString("\n"))
    }

    @Test
    fun `a chart with a change on the first step keeps it while another element enters`() {
        val scenario = Scenario("change on the first step", listOf(change(0, 20)), beats = 1)
        DocumentStageHarness(document(scenario, slideBefore = true, otherEnters = true)).use { h ->
            val during = h.seekSegment(h.entranceFromStateIndex(1), 0.5f).rgb()
            val rest = h.jumpAndSettle(Storyboard.Index(1, 0)).rgb()
            assertTrue(rest.first > 0 && near(during, rest), "during the entrance $during, at rest $rest")
        }
    }

    @Test
    fun `every segment ends the way the beat rests, live, settled, cold and in a still`() {
        val mismatches = mutableListOf<String>()
        for (scenario in scenarios) {
            val doc = document(scenario)
            DocumentStageHarness(doc).use { live ->
                DocumentStageHarness(doc, purpose = RenderPurpose.Still).use { still ->
                    for (beat in 1 until scenario.beats) {
                        val segment = live.valueStateIndex(0, beat - 1)
                        val end = live.seekSegment(segment, 0.9999f).rgb()
                        val cold = live.seekSegment(segment, 0.9999f, rebuildScene = true).rgb()
                        val settled = live.jumpAndSettle(Storyboard.Index(0, beat)).rgb()
                        val exported = still.jumpAndSettle(Storyboard.Index(0, beat)).rgb()
                        val seen = mapOf("end" to end, "cold" to cold, "settled" to settled, "still" to exported)
                        if (seen.values.any { !near(it, settled) }) mismatches += "${scenario.name}, beat $beat: $seen"
                    }
                }
            }
        }
        assertTrue(mismatches.isEmpty(), mismatches.joinToString("\n"))
    }
}
