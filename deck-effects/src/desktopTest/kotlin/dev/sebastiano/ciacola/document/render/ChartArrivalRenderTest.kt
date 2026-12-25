package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** What a chart with builds on its slide's first step shows while the slide arrives, before they play. */
class ChartArrivalRenderTest {

    private fun chart(builds: String) = """
        {
          "id": "c", "frame": { "x": 0, "y": 0, "w": 480, "h": 270 },
          "chart": {
            "type": "bar", "categories": ["A", "B"], "colors": ["#FF0000", "#00FF00"],
            "series": [{ "name": "r", "values": [10, 10] }, { "name": "g", "values": [20, 20] }]
          },
          "builds": [$builds]
        }
    """

    /** The frame at 90% of the [transition] to a slide whose chart has [builds]. */
    private fun arrival(transition: String, builds: String, matched: Boolean = false): RenderedFrame {
        val json = """
            {
              "format": 1, "id": "chart-arrival", "title": "Chart arrival",
              "stage": { "width": 480, "height": 270 },
              "themes": { "t": { "colors": { "background": "#000000", "foreground": "#000000" } } },
              "defaultTheme": "t",
              "slides": [
                { "id": "a", "beats": [{}], "transition": { "type": "$transition", "durationMs": 1000 }, "nodes": [${if (matched) chart("") else ""}] },
                { "id": "b", "beats": [{}], "nodes": [${chart(builds)}] }
              ]
            }
        """
        val document = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(json)).document
        return DocumentStageHarness(document).use { h -> h.seekSegment(h.crossFromStateIndex(0), 0.9f) }
    }

    private fun assertArrivesLikeWithoutBuilds(exit: String) {
        for ((transition, matched) in listOf("dissolve" to false, "magicMove" to false, "magicMove" to true)) {
            val name = if (matched) "$transition from the same chart" else transition
            val still = arrival(transition, builds = "", matched)
            assertTrue(still.countNonMatchingPixels(0, 0, 0) > 1000, "$name: the chart shows")
            assertFramesEqual(still, arrival(transition, exit, matched), "$name: the exit has not started yet")
        }
    }

    @Test
    fun `a chart that builds out on the first step arrives with its slide`() =
        assertArrivesLikeWithoutBuilds("""{ "kind": "exit", "beat": 0, "effect": "dissolve", "durationMs": 1000 }""")

    @Test
    fun `a chart that builds out by series on the first step arrives with its slide`() =
        assertArrivesLikeWithoutBuilds("""{ "kind": "exit", "beat": 0, "effect": "fadeMove", "by": "series", "durationMs": 1000 }""")

    @Test
    fun `a chart that builds in on the first step is not there yet`() {
        val frame = arrival("dissolve", """{ "kind": "enter", "beat": 0, "effect": "dissolve", "durationMs": 1000 }""")
        assertEquals(0, frame.countNonMatchingPixels(0, 0, 0))
    }
}
