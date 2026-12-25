package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/** Studio starts a tint on an element in the accent with `foreground`, because the default, the accent, shows nothing there. */
class ColorPulseOnAccentTest {

    /** How much the middle of an accent shape changes at most from the rest while an [effect] with [args] plays. */
    private fun change(effect: String, args: Map<String, JsonElement>): Float {
        val box = NodeSpec(
            id = "box",
            frame = FrameSpec(x = 100.0, y = 60.0, w = 200.0, h = 120.0),
            shape = ShapePayload(ShapeGeometry.Rect, fill = Fill.Solid("accent")),
            builds = listOf(Build.Emphasis(beat = 1, effect = effect, durationMs = 800, args = args)),
        )
        val slide = SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(box))
        return DocumentStageHarness(DeckDocument(id = "pulse", stage = compactStage(), slides = listOf(slide))).use { h ->
            val from = h.valueStateIndex(0, 0)
            val rest = h.seekSegment(from, 0f).run { pixelColor(width / 2, height / 2) }
            // On a whole element a sweep plays in the first part of its time, and a pulse has its peak later.
            listOf(0.12f, 0.3f, 0.5f).maxOf { at ->
                val shown = h.seekSegment(from, at).run { pixelColor(width / 2, height / 2) }
                maxOf(abs(rest.red - shown.red), abs(rest.green - shown.green), abs(rest.blue - shown.blue))
            }
        }
    }

    @Test
    fun `a pulse and a sweep to the foreground show on an accent shape`() {
        for (effect in listOf("colorPulse", "colorSweep")) {
            assertTrue(change(effect, emptyMap()) < 0.02f, "$effect to the accent shows nothing")
            assertTrue(change(effect, mapOf("color" to JsonPrimitive("foreground"))) > 0.1f, "$effect to the foreground shows")
        }
    }
}
