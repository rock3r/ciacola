package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** A change that gives a category another name fades from the old name to the new one. */
class ChartChangeLabelRenderTest {

    @Test
    fun `a category label does not jump to its new name when the change starts`() {
        for (type in listOf("bar", "line")) {
            val deck = """
                {
                  "format": 1, "id": "chart-labels", "title": "Chart labels",
                  "stage": { "width": 480, "height": 270 },
                  "themes": { "t": { "colors": { "background": "#000000", "foreground": "#FFFFFF" } } },
                  "defaultTheme": "t",
                  "slides": [{
                    "id": "s", "beats": [{}, {}],
                    "nodes": [{
                      "id": "c", "frame": { "x": 0, "y": 0, "w": 480, "h": 270 },
                      "chart": {
                        "type": "$type", "categories": ["Winter", "Summer"], "labelSize": 30, "colors": ["#FF0000"],
                        "series": [{ "name": "s", "values": [10, 20] }]
                      },
                      "builds": [{
                        "kind": "change", "beat": 1, "durationMs": 1000, "curve": "linear",
                        "set": { "chart": { "categories": ["January", "July"] } }
                      }]
                    }]
                  }]
                }
            """.trimIndent()
            val document = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(deck)).document
            DocumentStageHarness(document).use { h ->
                val (rest, started, after) = listOf(0f, 0.02f, 1f).map { h.seekSegment(h.valueStateIndex(0, 0), it) }
                val renamed = diffFrames(rest, after, tolerance = 60).differingPixels
                val jumped = diffFrames(rest, started, tolerance = 60).differingPixels
                assertTrue(renamed > 100, "$type: the names differ in $renamed pixels")
                assertTrue(jumped < renamed / 10, "$type: $jumped of $renamed pixels jump when the change starts")
            }
        }
    }
}
