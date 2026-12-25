package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Halfway through a change of chart data, each value is still where its category, slice or stack is. */
class ChartChangeRenderTest {

    /** The chart before, halfway and after a change from [before] to [after], both JSON fields of a chart. */
    private fun frames(type: String, before: String, after: String): List<RenderedFrame> {
        val deck = """
            {
              "format": 1, "id": "chart-change", "title": "Chart change",
              "stage": { "width": 480, "height": 270 },
              "themes": { "t": { "colors": { "background": "#000000", "foreground": "#000000" } } },
              "defaultTheme": "t",
              "slides": [{
                "id": "s", "beats": [{}, {}],
                "nodes": [{
                  "id": "c", "frame": { "x": 0, "y": 0, "w": 480, "h": 270 },
                  "chart": { "type": "$type", $before, "colors": ["#FF0000", "#00FF00", "#0000FF"] },
                  "builds": [{ "kind": "change", "beat": 1, "durationMs": 1000, "curve": "linear", "set": { "chart": { $after } } }]
                }]
              }]
            }
        """.trimIndent()
        val document = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(deck)).document
        return DocumentStageHarness(document).use { h ->
            listOf(0f, 0.5f, 1f).map { h.seekSegment(h.valueStateIndex(0, 0), it) }
        }
    }

    private fun RenderedFrame.has(x: Int, y: Int, channel: Int): Boolean {
        val p = pixelRgba(x, y)
        return (0..2).all { if (it == channel) p[it] > 160 else p[it] < 80 }
    }

    /** The rows of column [x] in the colour of [channel]. */
    private fun RenderedFrame.rows(x: Int, channel: Int): List<Int> = (0 until height).filter { has(x, it, channel) }

    private class Bar(val center: Int, val height: Int)

    /** The red bars from left to right. A bar that fades out is too dark to count. */
    private fun RenderedFrame.redBars(): List<Bar> {
        val heights = (0 until width).map { rows(it, RED).size }
        val bars = mutableListOf<Bar>()
        var x = 0
        while (x < width) {
            val end = (x until width).firstOrNull { heights[it] == 0 } ?: width
            if (end - x > 4) bars += Bar((x + end) / 2, heights[(x + end) / 2])
            x = maxOf(end, x) + 1
        }
        return bars
    }

    private fun values(vararg v: Int) = """"series": [{ "name": "s", "values": ${v.toList()} }]"""

    @Test
    fun `bars keep their category when the first one is removed`() {
        val (before, halfway, after) = frames(
            "bar",
            """"categories": ["Q1", "Q2", "Q3", "Q4"], ${values(40, 10, 20, 40)}""",
            """"categories": ["Q2", "Q3", "Q4"], ${values(10, 20, 40)}""",
        ).map { it.redBars() }
        assertEquals(listOf(4, 3, 3), listOf(before.size, halfway.size, after.size), "bars before, halfway and after")
        for (i in 0..2) {
            assertTrue(abs(halfway[i].height - after[i].height) <= 3, "bar $i keeps its value: ${halfway[i].height} of ${after[i].height}")
            val middle = (before[i + 1].center + after[i].center) / 2
            assertTrue(abs(halfway[i].center - middle) <= 3, "bar $i is on its way: ${halfway[i].center}, not $middle")
        }
    }

    @Test
    fun `bars move to their new place when they are sorted`() {
        val (before, halfway, after) = frames(
            "bar",
            """"categories": ["A", "B", "C"], ${values(10, 40, 20)}""",
            """"categories": ["B", "C", "A"], ${values(40, 20, 10)}""",
        ).map { it.redBars() }
        assertTrue(abs(halfway.maxOf { it.height } - after[0].height) <= 3, "the tallest bar keeps its value")
        val tallest = halfway.maxBy { it.height }.center
        assertTrue(tallest in after[0].center + 10..before[1].center - 10, "the tallest bar is on its way: $tallest")
    }

    @Test
    fun `a bar with a new name stays and changes its value`() {
        val (before, halfway, after) = frames(
            "bar",
            """"categories": ["A", "B"], ${values(40, 10)}""",
            """"categories": ["A", "C"], ${values(40, 30)}""",
        ).map { it.redBars() }
        val middle = (before[1].height + after[1].height) / 2
        assertTrue(abs(halfway[1].height - middle) <= 3, "halfway between the values: ${halfway[1].height}, not $middle")
        assertEquals(after[1].center, halfway[1].center)
    }

    @Test
    fun `a new slice opens after the slices before it`() {
        val halfway = frames(
            "pie",
            """"categories": ["A", "B"], ${values(50, 50)}""",
            """"categories": ["A", "B", "C"], ${values(50, 50, 100)}""",
        )[1]
        // A has the first three eighths of the ring, B the next three, C the last two.
        for ((turn, channel) in listOf(0.1 to RED, 0.3 to RED, 0.45 to GREEN, 0.65 to GREEN, 0.8 to BLUE, 0.95 to BLUE)) {
            val x = 240 + 104 * sin(turn * 2 * PI)
            val y = 135 - 104 * cos(turn * 2 * PI)
            assertTrue(halfway.has(x.toInt(), y.toInt(), channel), "at $turn of a turn: ${halfway.pixelRgba(x.toInt(), y.toInt()).toList()}")
        }
    }

    private fun stack(vararg v: Int) =
        v.withIndex().joinToString(prefix = "\"series\": [", postfix = "]") { (i, value) -> """{ "name": "s$i", "values": [$value] }""" }

    private fun assertStacked(frame: RenderedFrame, belowZero: Boolean) {
        val x = (0 until frame.width).filter { frame.rows(it, RED).isNotEmpty() }.let { (it.first() + it.last()) / 2 }
        val red = frame.rows(x, RED)
        val green = frame.rows(x, GREEN)
        assertTrue(red.size > 40 && green.size > 20, "both parts draw: ${red.size} and ${green.size} rows")
        assertEquals(red.last() - red.first() + 1, red.size, "nothing covers the first part")
        val gap = if (belowZero) green.first() - red.last() else red.first() - green.last()
        assertTrue(gap in 1..6, "the new part is next to the first one: $gap")
    }

    @Test
    fun `a new part of a stacked bar grows from the end of the stack`() {
        assertStacked(frames("stackedBar", """"categories": ["A"], ${stack(10)}""", stack(10, 10))[1], belowZero = false)
        assertStacked(frames("stackedBar", """"categories": ["A"], ${stack(-10)}""", stack(-10, -10))[1], belowZero = true)
        // The part is there from the start, but without a value.
        assertStacked(frames("stackedBar", """"categories": ["A"], ${stack(10, 0)}""", stack(10, 10))[1], belowZero = false)
    }

    private companion object {
        const val RED = 0
        const val GREEN = 1
        const val BLUE = 2
    }
}
