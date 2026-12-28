package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.RenderPurpose
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * An area chart draws its lines above all of its fills. A build by series must do the same, or the
 * fill of a later series covers the line of an earlier one until the step ends.
 */
class ChartAreaPiecesRestRenderTest {

    /** The green area is higher than the red one, so its fill lies over the whole red line. */
    private fun document(vararg builds: String): DeckDocument = assertIs<DeckDecodeResult.Success>(
        DeckDocumentCodec.decode(
            """
            {
              "format": 1, "id": "area-pieces", "title": "Area pieces",
              "stage": { "width": 480, "height": 270 },
              "themes": { "t": { "colors": { "background": "#000000", "foreground": "#000000" } } },
              "defaultTheme": "t",
              "slides": [{
                "id": "s", "beats": [{}, {}, {}],
                "nodes": [{
                  "id": "c", "frame": { "x": 0, "y": 0, "w": 480, "h": 270 },
                  "chart": {
                    "type": "area", "categories": ["A", "B", "C"], "colors": ["#FF0000", "#00FF00"],
                    "series": [{ "name": "r", "values": [15, 15, 15] }, { "name": "g", "values": [20, 20, 20] }]
                  },
                  "builds": [${builds.joinToString(", ")}]
                }]
              }]
            }
            """.trimIndent(),
        ),
    ).document

    private fun build(kind: String, beat: Int, effect: String, extra: String = "") =
        """{ "kind": "$kind", "beat": $beat, "effect": "$effect", "by": "series", "durationMs": 400, "curve": "linear"$extra }"""

    private fun assertSame(rest: RenderedFrame, moving: RenderedFrame, message: String) {
        val diff = diffFrames(rest, moving, tolerance = 12)
        assertTrue(
            diff.differingPixels <= 20,
            "$message: ${diff.differingPixels} pixels differ, by up to ${diff.maxChannelDelta}",
        )
    }

    /** Pixels of the red line at full strength: a fill over the line makes it darker. */
    private fun RenderedFrame.redLinePixels(): Int {
        var count = 0
        for (y in 0 until height) for (x in 0 until width) {
            val p = pixelRgba(x, y)
            if (p[0] > 240 && p[1] < 20 && p[2] < 20) count++
        }
        return count
    }

    @Test
    fun `an area chart by series ends its step as it rests`() {
        for (effect in listOf("fadeMove", "dissolve", "appear")) {
            val doc = document(build("enter", 1, effect))
            DocumentStageHarness(doc).use { live ->
                val end = live.seekSegment(live.valueStateIndex(0, 0), 0.9999f)
                val rest = live.jumpAndSettle(Storyboard.Index(0, 1))
                assertTrue(rest.redLinePixels() > 100, "$effect: the red line shows at rest")
                assertSame(rest, end, "$effect: the last frame and the step at rest")
                DocumentStageHarness(doc, purpose = RenderPurpose.Still).use { still ->
                    assertSame(still.jumpAndSettle(Storyboard.Index(0, 1)), end, "$effect: the last frame and the still")
                }
            }
        }
    }

    @Test
    fun `an area chart with one series per beat ends its last step as it rests`() {
        DocumentStageHarness(document(build("enter", 1, "fadeMove", """, "perBeat": true"""))).use { live ->
            for (beat in 1..2) {
                val end = live.seekSegment(live.valueStateIndex(0, beat - 1), 0.9999f)
                val rest = live.jumpAndSettle(Storyboard.Index(0, beat))
                assertTrue(rest.redLinePixels() > 100, "beat $beat: the red line shows at rest")
                assertSame(rest, end, "beat $beat")
            }
        }
    }

    @Test
    fun `an area chart starts to leave by series as it rests`() {
        DocumentStageHarness(document(build("exit", 1, "fadeMove"))).use { live ->
            val rest = live.jumpAndSettle(Storyboard.Index(0, 0))
            assertTrue(rest.redLinePixels() > 100, "the red line shows at rest")
            assertSame(rest, live.seekSegment(live.valueStateIndex(0, 0), 0.0001f), "the first frame of the exit")
        }
    }
}
