package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CURRENT_DECK_FORMAT_VERSION
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import kotlin.test.Test
import kotlin.test.assertEquals

/** An exit of an element that is not on the slide: the element must not show up only to leave. */
class HiddenNodeExitTest {

    private fun doc(vararg builds: Build) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "hidden-exit",
        defaultTheme = "t",
        themes = mapOf("t" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = List(3) { BeatSpec() },
                nodes = listOf(
                    NodeSpec(
                        id = "n",
                        frame = FrameSpec(100.0, 100.0, 200.0, 100.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect),
                        builds = builds.toList(),
                    ),
                ),
            ),
        ),
    )

    /** The alpha that the builds give the element [t] ms into the step from [fromBeat] to the next one. */
    private fun alphaAt(d: DeckDocument, fromBeat: Int, t: Float): Float {
        val slide = d.slides.single()
        val plan = SegmentPlanner.planSegment(d, "s0", beat = fromBeat + 1)
        return DocumentMotionEvaluator.evaluateNode(
            rawNode = slide.nodes.single(),
            slide = slide,
            clock = DeckClock(DocSegment.Beat("s0", fromBeat), t = t, effMs = plan.segmentMs.toFloat()),
            segmentPlan = plan,
            stageSize = Size(1920f, 1080f),
            densityValue = 1f,
            colorResolver = DocumentColorResolver(themeSpec = d.themes["t"], baseTheme = resolveDeckTheme(d, "t")),
            reducedMotion = false,
        ).layerState.alpha
    }

    @Test
    fun `an exit on a step before the element enters shows nothing`() {
        val d = doc(
            Build.Exit(beat = 1, effect = "dissolve", durationMs = 400),
            Build.Enter(beat = 2, effect = "dissolve", durationMs = 400),
        )
        for (t in listOf(0f, 100f, 200f, 400f)) assertEquals(0f, alphaAt(d, fromBeat = 0, t = t), 0.001f, "at $t ms of the exit")
        assertEquals(1f, alphaAt(d, fromBeat = 1, t = 400f), 0.001f, "the enter still shows it")
    }

    @Test
    fun `a second exit does not bring the element back`() {
        val d = doc(
            Build.Exit(beat = 1, effect = "dissolve", durationMs = 400),
            Build.Exit(beat = 2, effect = "dissolve", durationMs = 400),
        )
        assertEquals(1f, alphaAt(d, fromBeat = 0, t = 0f), 0.001f, "the first exit starts from the element in place")
        for (t in listOf(0f, 100f, 200f, 400f)) assertEquals(0f, alphaAt(d, fromBeat = 1, t = t), 0.001f, "at $t ms of the second exit")
    }
}
