package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.effects.v2.SlideTransitionV2
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** A deck file with a curve name that Ciacola does not know loads with a lint error, and it still plays, as linear. */
class UnknownCurvePresetTest {

    /** The deck that a file with [curve] on a build and on a transition loads as. */
    private fun load(curve: String): DeckDecodeResult.Success = assertIs<DeckDecodeResult.Success>(
        DeckDocumentCodec.decode(
            """
            {
              "format": 1,
              "id": "d",
              "defaultTheme": "t",
              "themes": { "t": { "preset": "stageDark" } },
              "slides": [
                {
                  "id": "s",
                  "beats": [{}, {}],
                  "transition": { "type": "push", "durationMs": 600, "curve": "$curve" },
                  "nodes": [
                    {
                      "id": "n",
                      "frame": { "x": 0, "y": 0, "w": 80, "h": 40 },
                      "shape": { "geometry": "rect" },
                      "builds": [{ "kind": "exit", "beat": 1, "effect": "zoom", "durationMs": 1000, "args": { "toScale": 0.5 }, "curve": "$curve" }]
                    }
                  ]
                },
                { "id": "next", "beats": [{}], "nodes": [] }
              ]
            }
            """.trimIndent(),
        ),
    )

    private fun colors(deck: DeckDocument) = DocumentColorResolver(themeSpec = deck.themes["t"], baseTheme = resolveDeckTheme(deck, "t"))

    /** The scale and the fade of the element while its build plays. */
    private fun motion(deck: DeckDocument): List<Float> = listOf(100f, 250f, 500f, 750f, 900f).flatMap { t ->
        val slide = deck.slides.first()
        val layer = DocumentMotionEvaluator.evaluateNode(
            rawNode = slide.nodes.single(),
            slide = slide,
            clock = DeckClock(DocSegment.Beat("s", 0), t = t, effMs = 1000f),
            segmentPlan = SegmentPlanner.planSegment(deck, "s", beat = 1),
            stageSize = Size(400f, 240f),
            densityValue = 1f,
            colorResolver = colors(deck),
            reducedMotion = false,
        ).layerState
        listOf(layer.scaleX, layer.alpha)
    }

    private fun transition(deck: DeckDocument): SlideTransitionV2 =
        assertNotNull(deck.slides.first().transition).toSlideTransitionV2(colors(deck))

    @Test
    fun `a build and a transition with an unknown curve play as linear`() {
        val unknown = load("easeOutBack")
        assertTrue(unknown.lintIssues.any { it.code == "UNKNOWN_CURVE_PRESET" }, "the file loads, with a lint error")

        val linear = load("linear").document
        val moved = motion(unknown.document)
        assertTrue(moved.first() > moved[8], "the element shrinks")
        for ((expected, actual) in motion(linear).zip(moved)) assertEquals(expected, actual, 1e-3f)

        val played = assertIs<SlideTransitionV2.Push>(transition(unknown.document))
        val expected = assertIs<SlideTransitionV2.Push>(transition(linear))
        for (at in listOf(0.1f, 0.5f, 0.9f)) assertEquals(expected.curve.sample(at), played.curve.sample(at), 1e-3f)
    }
}
