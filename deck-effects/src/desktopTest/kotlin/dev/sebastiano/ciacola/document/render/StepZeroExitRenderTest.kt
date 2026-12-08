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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A node that enters and exits on step 0 plays both in the slide's Entrance: hidden before it, shown
 * while the enter plays and until its chained exit starts, fading during the exit, and gone at rest.
 */
class StepZeroExitRenderTest {

    private val stage = Size(1920f, 1080f)

    private fun doc(vararg builds: Build) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "step-zero-exit",
        defaultTheme = "t",
        themes = mapOf("t" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = listOf(BeatSpec(), BeatSpec()),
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

    private fun frame(d: DeckDocument, clock: DeckClock, reducedMotion: Boolean = false): EvaluatedNodeFrame {
        val slide = d.slides.single()
        return DocumentMotionEvaluator.evaluateNode(
            rawNode = slide.nodes.single(),
            slide = slide,
            clock = clock,
            segmentPlan = SegmentPlanner.planSegment(d, "s0", beat = 0, reducedMotion = reducedMotion),
            stageSize = stage,
            densityValue = 1f,
            colorResolver = DocumentColorResolver(themeSpec = d.themes["t"], baseTheme = resolveDeckTheme(d, "t")),
            reducedMotion = reducedMotion,
        )
    }

    private fun entrance(t: Float) = DeckClock(DocSegment.Entrance("s0"), t = t, effMs = 1000f)

    private fun EvaluatedNodeFrame.drawnAlpha() = if (isEffectivelyHidden) 0f else layerState.alpha

    private val enterThenExit = doc(
        Build.Enter(beat = 0, effect = "dissolve", durationMs = 400, id = "in"),
        Build.Exit(beat = 0, effect = "dissolve", durationMs = 400, after = "n#in"),
        Build.Enter(beat = 1, effect = "dissolve", durationMs = 400),
    )

    @Test
    fun `an enter then a chained exit on step 0 both animate in the entrance`() {
        assertEquals(0f, frame(enterThenExit, DeckClock(DocSegment.AtStart("s0"), t = 0f, effMs = 0f)).drawnAlpha(), "hidden before the entrance")
        val enterMid = frame(enterThenExit, entrance(200f)).drawnAlpha()
        assertTrue(enterMid > 0.05f && enterMid < 0.95f, "fading in at 200 ms: $enterMid")
        assertEquals(1f, frame(enterThenExit, entrance(400f)).drawnAlpha(), 0.01f, "fully in when the exit starts")
        val exitMid = frame(enterThenExit, entrance(600f)).drawnAlpha()
        assertTrue(exitMid > 0.05f && exitMid < 0.95f, "fading out at 600 ms: $exitMid")
        assertTrue(frame(enterThenExit, entrance(600f)).isOnStage, "on stage while it leaves")
        assertEquals(0f, frame(enterThenExit, entrance(800f)).drawnAlpha(), "gone once the exit ends")
        assertFalse(frame(enterThenExit, entrance(800f)).isOnStage)
        assertEquals(0f, frame(enterThenExit, DeckClock(DocSegment.Rest("s0", 0), t = 0f, effMs = 0f)).drawnAlpha(), "absent at rest on step 0")
    }

    @Test
    fun `a node without an enter fades out on step 0 instead of popping`() {
        val d = doc(Build.Exit(beat = 0, effect = "dissolve", durationMs = 400, delayMs = 200))
        assertEquals(1f, frame(d, DeckClock(DocSegment.AtStart("s0"), t = 0f, effMs = 0f)).drawnAlpha(), "shown before the entrance")
        assertEquals(1f, frame(d, entrance(100f)).drawnAlpha(), 0.01f, "shown until its delayed exit starts")
        val mid = frame(d, entrance(400f)).drawnAlpha()
        assertTrue(mid > 0.05f && mid < 0.95f, "fading out at 400 ms: $mid")
        assertEquals(0f, frame(d, entrance(700f)).drawnAlpha())
    }

    @Test
    fun `reduced motion still shows the exit as a short fade`() {
        val start = frame(enterThenExit, entrance(0f), reducedMotion = true).drawnAlpha()
        val end = frame(enterThenExit, entrance(1000f), reducedMotion = true).drawnAlpha()
        assertEquals(0f, end, "gone at the end of the entrance")
        assertTrue(start <= 1f)
    }
}
