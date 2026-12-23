package dev.sebastiano.ciacola.document.render

import dev.c5inco.charts.core.BarLayout
import dev.c5inco.charts.core.BarMark
import dev.c5inco.charts.core.CartesianChart
import dev.c5inco.charts.core.PieChart
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.ChartType
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import dev.bnorm.storyboard.Storyboard

/** `chart` nodes map to compose-charts specs and animate on the deck clock, not on their own (#73). */
class ChartRenderTest {

    @Test
    fun `payloads map to chart specs`() {
        val bar = ChartPayload(ChartType.StackedBar, listOf("A", "B", "C"), listOf(ChartSeries("s", listOf(1.0, 2.0))))
        val mark = assertIs<BarMark>(assertIs<CartesianChart>(bar.toChartSpec()).marks.single())
        assertEquals(BarLayout.Stacked, mark.layout)
        val values = mark.series.single().values
        assertEquals(listOf(1.0, 2.0), values.take(2))
        assertTrue(values[2].isNaN(), "a missing value is a gap")
        val infinite = ChartPayload(ChartType.Bar, listOf("A"), listOf(ChartSeries("s", listOf(Double.POSITIVE_INFINITY)))).toChartSpec()
        assertTrue(assertIs<BarMark>(assertIs<CartesianChart>(infinite).marks.single()).series.single().values.single().isNaN(), "an infinite value is a gap")

        val pie = assertIs<PieChart>(
            ChartPayload(ChartType.Pie, listOf("x", "y"), listOf(ChartSeries("s", listOf(3.0, -1.0)))).toChartSpec(),
        )
        assertEquals(listOf(3.0, 0.0), pie.slices.map { it.value })

        assertNull(ChartPayload(ChartType.Bar, listOf("A"), emptyList()).toChartSpec())
        assertNull(ChartPayload(ChartType.Line, emptyList(), listOf(ChartSeries("s", listOf(1.0)))).toChartSpec())
    }

    private val deck = """
        {
          "format": 1, "id": "chart-test", "title": "Chart test",
          "stage": { "width": 480, "height": 270 },
          "themes": { "t": { "colors": { "background": "#000000", "foreground": "#000000" } } },
          "defaultTheme": "t",
          "slides": [{
            "id": "s", "beats": [{}, {}, {}],
            "nodes": [{
              "id": "c", "frame": { "x": 0, "y": 0, "w": 480, "h": 270 },
              "chart": { "type": "bar", "categories": ["A", "B"], "series": [{ "name": "s", "values": [5, 20] }], "colors": ["#FF0000"] },
              "builds": [
                { "kind": "enter", "beat": 1, "effect": "appear", "durationMs": 1000 },
                { "kind": "change", "beat": 2, "durationMs": 1000, "set": { "chart": { "series": [{ "name": "s", "values": [20, 5] }] } } }
              ]
            }]
          }]
        }
    """.trimIndent()

    /** Red bar pixels in the left half (category A) and right half (category B). */
    private fun RenderedFrame.bars(): Pair<Int, Int> {
        var left = 0
        var right = 0
        for (y in 0 until height) for (x in 0 until width) {
            val p = pixelRgba(x, y)
            if (p[0] > 160 && p[1] < 80 && p[2] < 80) if (x < width / 2) left++ else right++
        }
        return left to right
    }

    @Test
    fun `entrance grows the bars and a data change tweens them, deterministically`() {
        val doc = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(deck)).document
        DocumentStageHarness(doc).use { h ->
            val enter = h.valueStateIndex(0, 0)
            val change = h.valueStateIndex(0, 1)
            val (restA, restB) = h.jumpAndSettle(dev.bnorm.storyboard.Storyboard.Index(0, 1)).bars()
            assertTrue(restB > restA * 3, "rest before the change: A=$restA B=$restB")

            val midEnter = h.seekSegment(enter, 0.5f)
            val (growA, growB) = midEnter.bars()
            assertTrue(growB in 1 until restB, "mid-entrance B grows from the baseline: $growB of $restB")
            assertTrue(growA < restA, "mid-entrance A grows too: $growA of $restA")

            val midChange = h.seekSegment(change, 0.5f)
            val (midA, midB) = midChange.bars()
            assertTrue(midA in (restA + 1) until restB, "mid-change A is between 5 and 20: $midA ($restA..$restB)")
            assertTrue(midB in (restA + 1) until restB, "mid-change B is between 20 and 5: $midB ($restA..$restB)")

            // Seeking to the same moment again, cold, draws the same frame.
            assertFramesEqual(midChange, h.seekSegment(change, 0.5f), "mid-change frame repeats on a cold seek")
            assertFramesEqual(midEnter, h.seekSegment(enter, 0.5f), "mid-entrance frame repeats on a cold seek")
        }
    }

    @Test
    fun `a label size of zero or less draws the labels at the default size`() {
        fun frame(chartExtra: String, set: String): RenderedFrame {
            val json = """
                {
                  "format": 1, "id": "chart-labels", "title": "Chart labels",
                  "stage": { "width": 480, "height": 270 },
                  "themes": { "t": { "colors": { "background": "#000000", "foreground": "#FFFFFF" } } },
                  "defaultTheme": "t",
                  "slides": [{
                    "id": "s", "beats": [{}, {}],
                    "nodes": [{
                      "id": "c", "frame": { "x": 0, "y": 0, "w": 480, "h": 270 },
                      "chart": { "categories": ["A", "B"], "series": [{ "name": "s", "values": [5, 20] }]$chartExtra },
                      "builds": [{ "kind": "change", "beat": 1, "set": { "chart": { $set } } }]
                    }]
                  }]
                }
            """.trimIndent()
            val doc = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(json)).document
            return DocumentStageHarness(doc).use { it.jumpAndSettle(Storyboard.Index(0, 1)) }
        }
        val default = frame(chartExtra = "", set = "")
        for (size in listOf("0", "-5")) {
            assertFramesEqual(default, frame(""", "labelSize": $size""", set = ""), "labelSize $size as authored")
            assertFramesEqual(default, frame(""", "labelSize": 48""", set = """"labelSize": $size"""), "labelSize $size set by a change")
        }
    }

    private val sequenced = """
        {
          "format": 1, "id": "chart-sequence", "title": "Chart sequence",
          "stage": { "width": 480, "height": 270 },
          "themes": { "t": { "colors": { "background": "#000000", "foreground": "#000000" } } },
          "defaultTheme": "t",
          "slides": [{
            "id": "s", "beats": [{}, {}],
            "nodes": [{
              "id": "c", "frame": { "x": 0, "y": 0, "w": 480, "h": 270 },
              "chart": { "type": "bar", "categories": ["A", "B"], "series": [{ "name": "s", "values": [5, 20] }], "colors": ["#FF0000"] },
              "builds": [
                { "kind": "enter", "beat": 1, "effect": "dissolve", "durationMs": 1000, "curve": "linear" },
                { "kind": "change", "beat": 1, "durationMs": 1000, "curve": "linear", "set": { "chart": { "series": [{ "name": "s", "values": [20, 20] }] } } },
                { "kind": "change", "beat": 1, "durationMs": 1000, "curve": "linear", "set": { "chart": { "series": [{ "name": "s", "values": [10, 20] }] } } },
                { "kind": "exit", "beat": 1, "effect": "dissolve", "durationMs": 1000, "curve": "linear" }
              ]
            }]
          }]
        }
    """.trimIndent()

    /** Bar A's height as a fraction of bar B's, which stays at the top of the axis. */
    private fun RenderedFrame.ratio(): Float {
        val (a, b) = bars()
        assertTrue(b > 0, "bar B is drawn")
        return a.toFloat() / b
    }

    @Test
    fun `builds sequenced on one beat each animate the chart in turn, both ways`() {
        val doc = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(sequenced)).document
        DocumentStageHarness(doc).use { h ->
            val segment = h.valueStateIndex(0, 0)
            // Enter 0..1000 ms, change to 20 1000..2000, change to 10 2000..3000, exit 3000..4000.
            assertTrue(h.seekSegment(segment, 0.24f).ratio() in 0.15f..0.35f, "entrance shows the starting data")
            val firstChange = h.seekSegment(segment, 0.375f).ratio()
            assertTrue(firstChange in 0.4f..0.85f, "A grows from 5 towards 20 after the entrance: $firstChange")
            assertTrue(h.seekSegment(segment, 0.49f).ratio() > 0.9f, "A reaches 20")
            val secondChange = h.seekSegment(segment, 0.625f).ratio()
            assertTrue(secondChange in 0.6f..0.9f, "A shrinks from 20 towards 10: $secondChange")
            val exiting = h.seekSegment(segment, 0.76f).ratio()
            assertTrue(exiting in 0.4f..0.6f, "the exit starts from the last data: $exiting")

            h.jumpAndSettle(Storyboard.Index(0, 1))
            val (back, _) = h.advanceAndCaptureAt(dev.bnorm.storyboard.AdvanceDirection.Backward, 0.375f)
            val backward = back.ratio()
            assertTrue(backward in 0.4f..0.85f, "stepping back passes through the first change too: $backward")
        }
    }
}
