package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.ChartType
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** A `change` that takes all the data from a chart, or gives an empty one its first data, plays over its duration. */
class ChartEmptiedRenderTest {

    private val data = """"categories": ["A", "B"], "series": [{ "name": "s", "values": [5, 20] }], "colors": ["#FF0000"]"""

    // White has three times the ink of the red data, so a chart that takes the other side's colours shows.
    private val empties = listOf(""""series": [], "colors": ["#FFFFFF"]""", """"categories": [], "colors": ["#FFFFFF"]""")

    /** Runs [block] on a one second linear change of a [type] chart, on a black slide with nothing else on it. */
    private fun onChange(type: ChartType, before: String, after: String, block: DocumentStageHarness.() -> Unit) {
        val json = """
            {
              "format": 1, "id": "emptied", "title": "Emptied",
              "stage": { "width": 480, "height": 270 },
              "themes": { "t": { "colors": { "background": "#000000", "foreground": "#000000" } } },
              "defaultTheme": "t",
              "slides": [{
                "id": "s", "beats": [{}, {}],
                "nodes": [{
                  "id": "c", "frame": { "x": 0, "y": 0, "w": 480, "h": 270 },
                  "chart": { "type": "${type.name.replaceFirstChar(Char::lowercase)}", $before },
                  "builds": [{ "kind": "change", "beat": 1, "durationMs": 1000, "curve": "linear", "set": { "chart": { $after } } }]
                }]
              }]
            }
        """.trimIndent()
        DocumentStageHarness(assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(json)).document).use(block)
    }

    private fun RenderedFrame.ink(): Float = rgba.indices.filter { it % 4 != 3 }.sumOf { rgba[it].toInt() and 0xFF }.toFloat()

    @Test
    fun `a chart that loses all its data fades out over the change, both ways`() {
        for (type in ChartType.entries) for (empty in empties) onChange(type, data, empty) {
            val full = jumpAndSettle(Storyboard.Index(0, 0)).ink()
            for (part in listOf(0.01f, 0.25f, 0.5f, 0.75f)) {
                assertEquals(1f - part, seekSegment(valueStateIndex(0, 0), part).ink() / full, 0.05f, "$type, $empty, at $part")
            }
            assertEquals(0f, jumpAndSettle(Storyboard.Index(0, 1)).ink(), "$type, $empty, at rest")
            val (back, _) = advanceAndCaptureAt(AdvanceDirection.Backward, 0.5f)
            assertEquals(0.5f, back.ink() / full, 0.05f, "$type, $empty, stepping back")
        }
    }

    @Test
    fun `an empty chart that gets data appears without a jump`() {
        for (type in ChartType.entries) for (empty in empties) onChange(type, empty, data) {
            val full = jumpAndSettle(Storyboard.Index(0, 1)).ink()
            val shown = (0..20).map { seekSegment(valueStateIndex(0, 0), it / 20f).ink() / full }
            assertEquals(0f, shown.first(), "$type, $empty, at the start")
            assertEquals(1f, shown.last(), 0.01f, "$type, $empty, at the end")
            val jump = shown.zipWithNext { a, b -> abs(b - a) }.max()
            assertTrue(jump < 0.2f, "$type, $empty jumps by $jump: $shown")
        }
    }
}
