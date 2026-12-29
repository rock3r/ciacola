package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** In a change that removes a series or a slice, the ones that stay go smoothly from their old colour to their new one. */
class ChartChangeColorRenderTest {

    /** Runs [block] on a one second linear change from [before] to [after], both JSON fields of a chart. */
    private fun onChange(before: String, after: String, block: (at: (Float) -> RenderedFrame) -> Unit) {
        val deck = """
            {
              "format": 1, "id": "chart-colors", "title": "Chart colors",
              "stage": { "width": 480, "height": 270 },
              "themes": { "t": { "colors": { "background": "#000000", "foreground": "#000000" } } },
              "defaultTheme": "t",
              "slides": [{
                "id": "s", "beats": [{}, {}],
                "nodes": [{
                  "id": "c", "frame": { "x": 0, "y": 0, "w": 480, "h": 270 },
                  "chart": { $before },
                  "builds": [{ "kind": "change", "beat": 1, "durationMs": 1000, "curve": "linear", "set": { "chart": { $after } } }]
                }]
              }]
            }
        """.trimIndent()
        val document = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(deck)).document
        DocumentStageHarness(document).use { h -> block { h.seekSegment(h.valueStateIndex(0, 0), it) } }
    }

    private fun RenderedFrame.count(isColor: (IntArray) -> Boolean): Int =
        (0 until height).sumOf { y -> (0 until width).count { x -> isColor(pixelRgba(x, y)) } }

    private fun RenderedFrame.greens() = count { it[1] > 200 && it[0] < 60 && it[2] < 60 }

    private fun RenderedFrame.blues() = count { it[2] > 200 && it[0] < 60 && it[1] < 60 }

    private fun assertNear(expected: Int, actual: Int, message: String) =
        assertTrue(expected > 100 && abs(actual - expected) <= expected / 10, "$message: $actual pixels, not $expected")

    private val three = """"series": [
        { "name": "a", "values": [20, 20] }, { "name": "b", "values": [20, 20] }, { "name": "c", "values": [20, 20] }]"""
    private val withoutFirst = """"series": [{ "name": "b", "values": [20, 20] }, { "name": "c", "values": [20, 20] }]"""
    private val colors = """"colors": ["#FF0000", "#00FF00", "#0000FF"]"""

    @Test
    fun `the series that stay do not jump to another colour when the first one goes`() {
        for (type in listOf("bar", "stackedBar")) {
            onChange(""""type": "$type", "categories": ["A", "B"], $three, $colors""", withoutFirst) { at ->
                val rest = at(0f)
                val started = at(START)
                val changed = diffFrames(rest, started, tolerance = 60).differingPixels
                assertTrue(changed < 480 * 270 / 50, "$type: $changed pixels jump when the change starts")
            }
        }
    }

    @Test
    fun `the lines that stay do not jump to another colour when the first one goes`() {
        val b = """{ "name": "b", "values": [10, 10] }"""
        val c = """{ "name": "c", "values": [20, 20] }"""
        val before = """"type": "line", "categories": ["A", "B"], "series": [{ "name": "a", "values": [15, 15] }, $b, $c], $colors"""
        onChange(before, """"series": [$b, $c]""") { at ->
            val rest = at(0f)
            val started = at(START)
            assertNear(rest.greens(), started.greens(), "b is still green")
            assertNear(rest.blues(), started.blues(), "c is still blue")
        }
    }

    @Test
    fun `the slices that stay do not jump to another colour when the first one goes`() {
        val before = """"type": "pie", "categories": ["A", "B", "C"], "series": [{ "name": "s", "values": [10, 20, 20] }], $colors"""
        onChange(before, """"categories": ["B", "C"], "series": [{ "name": "s", "values": [20, 20] }]""") { at ->
            val rest = at(0f)
            val started = at(START)
            assertNear(rest.greens(), started.greens(), "B is still green")
            assertNear(rest.blues(), started.blues(), "C is still blue")
        }
    }

    @Test
    fun `a series keeps its colour when the change takes the colour of the first one away too`() {
        val before = """"type": "bar", "categories": ["A", "B"], $three, $colors"""
        onChange(before, """$withoutFirst, "colors": ["#00FF00", "#0000FF"]""") { at ->
            val rest = at(0f)
            for (part in listOf(START, 0.45f, 0.55f)) {
                val frame = at(part)
                assertTrue(frame.greens() > rest.greens() * 0.9, "b is green at $part: ${frame.greens()} of ${rest.greens()}")
                assertTrue(frame.blues() > rest.blues() * 0.9, "c is blue at $part: ${frame.blues()} of ${rest.blues()}")
            }
        }
    }

    private companion object {
        /** So early that nothing has moved by a visible amount. */
        const val START = 0.005f
    }
}
