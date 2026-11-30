package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Chart `by` units draw their pieces in order on the deck clock, and `perBeat` rests between them (#71). */
class ChartPieceRenderTest {

    private fun deck(build: String, beats: Int) = """
        {
          "format": 1, "id": "chart-pieces", "title": "Chart pieces",
          "stage": { "width": 480, "height": 270 },
          "themes": { "t": { "colors": { "background": "#000000", "foreground": "#000000" } } },
          "defaultTheme": "t",
          "slides": [{
            "id": "s", "beats": [${List(beats) { "{}" }.joinToString(", ")}],
            "nodes": [{
              "id": "c", "frame": { "x": 0, "y": 0, "w": 480, "h": 270 },
              "chart": {
                "type": "bar", "categories": ["A", "B"], "colors": ["#FF0000", "#00FF00"],
                "series": [{ "name": "r", "values": [10, 20] }, { "name": "g", "values": [20, 10] }]
              },
              "builds": [$build]
            }]
          }]
        }
    """.trimIndent()

    private fun harness(build: String, beats: Int) =
        DocumentStageHarness(assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(deck(build, beats))).document)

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

    @Test
    fun `by series grows the axes, then each series after the one before`() {
        harness("""{ "kind": "enter", "beat": 1, "effect": "fadeMove", "by": "series", "durationMs": 1000 }""", beats = 2).use { h ->
            val (red, green) = h.jumpAndSettle(Storyboard.Index(0, 1)).series()
            assertTrue(red > 0 && green > 0, "both series at rest: $red, $green")
            val enter = h.valueStateIndex(0, 0)
            // Axes 0..1000 ms, red 1000..2000, green 2000..3000.
            assertEquals(0 to 0, h.seekSegment(enter, 0.3f).series(), "only the axes while they arrive")
            val (midRed, midGreen) = h.seekSegment(enter, 0.6f).series()
            assertTrue(midRed in 1 until red && midGreen == 0, "red grows, green waits: $midRed/$red, $midGreen")
            val late = h.seekSegment(enter, 0.9f)
            val (lateRed, lateGreen) = late.series()
            assertTrue(lateRed == red && lateGreen in 1 until green, "red in place, green grows: $lateRed/$red, $lateGreen/$green")
            assertFramesEqual(late, h.seekSegment(enter, 0.9f), "the same moment draws the same frame")
        }
    }

    @Test
    fun `perBeat rests with only the pieces delivered so far`() {
        harness("""{ "kind": "enter", "beat": 1, "effect": "fadeMove", "by": "series", "perBeat": true, "durationMs": 1000 }""", beats = 4).use { h ->
            val (red1, green1) = h.jumpAndSettle(Storyboard.Index(0, 1)).series()
            assertTrue(red1 > 0 && green1 == 0, "beat 1: red only ($red1, $green1)")
            val (red2, green2) = h.jumpAndSettle(Storyboard.Index(0, 2)).series()
            assertTrue(red2 == red1 && green2 > 0, "beat 2: red and green ($red2, $green2)")
            val (midRed, midGreen) = h.seekSegment(h.valueStateIndex(0, 1), 0.5f).series()
            assertTrue(midRed == red1 && midGreen in 1 until green2, "stepping to beat 2 grows green only ($midRed, $midGreen)")
            assertEquals(red1 to 0, h.jumpAndSettle(Storyboard.Index(0, 1)).series(), "back on beat 1, green is gone again")
            assertEquals(red2 to green2, h.jumpAndSettle(Storyboard.Index(0, 3)).series(), "nothing is left for beat 3")
        }
    }
}
