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
import dev.sebastiano.ciacola.document.MagicMoveElementSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Whether a node is on stage at the playhead comes from its build timing, not its opacity: off
 * before its build-in starts, on during and after it, on while its build-out plays, and off once it
 * has finished.
 */
class NodeOnStageTimingTest {

    private val stage = Size(1920f, 1080f)

    private fun doc(vararg builds: Build, opacity: Double = 1.0) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "on-stage",
        defaultTheme = "t",
        themes = mapOf("t" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "n",
                        frame = FrameSpec(100.0, 100.0, 200.0, 100.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect),
                        opacity = opacity,
                        builds = builds.toList(),
                    ),
                ),
            ),
        ),
    )

    private fun onStage(d: DeckDocument, clock: DeckClock, planBeat: Int = 1): Boolean = frame(d, clock, planBeat).isOnStage

    private fun frame(d: DeckDocument, clock: DeckClock, planBeat: Int = 1): EvaluatedNodeFrame {
        val slide = d.slides.single()
        return DocumentMotionEvaluator.evaluateNode(
            rawNode = slide.nodes.single(),
            slide = slide,
            clock = clock,
            segmentPlan = SegmentPlanner.planSegment(d, "s0", beat = planBeat, reducedMotion = false),
            stageSize = stage,
            densityValue = 1f,
            colorResolver = DocumentColorResolver(themeSpec = d.themes["t"], baseTheme = resolveDeckTheme(d, "t")),
            reducedMotion = false,
        )
    }

    /** Asserts that the renderer draws the node exactly when it is on stage, at [t] ms. */
    private fun assertAgrees(d: DeckDocument, t: Float, expectedOnStage: Boolean) {
        val f = frame(d, playing(0, t))
        assertEquals(expectedOnStage, f.isOnStage, "on stage at $t ms")
        val drawn = !f.isEffectivelyHidden && f.layerState.alpha > 0f
        assertEquals(expectedOnStage, drawn, "drawn at $t ms (alpha ${f.layerState.alpha}, hidden ${f.isEffectivelyHidden})")
    }

    @Test
    fun `an instantaneous build-in with a delay is on stage exactly when the renderer shows it`() {
        val d = doc(Build.Enter(beat = 1, effect = "dissolve", delayMs = 500, durationMs = 0))
        assertAgrees(d, 499f, expectedOnStage = false)
        assertAgrees(d, 500f, expectedOnStage = true)
        assertAgrees(d, 501f, expectedOnStage = true)
    }

    @Test
    fun `an instantaneous build-out with a delay is off stage exactly when the renderer hides it`() {
        val d = doc(Build.Exit(beat = 1, effect = "dissolve", delayMs = 500, durationMs = 0))
        assertAgrees(d, 499f, expectedOnStage = true)
        assertAgrees(d, 500f, expectedOnStage = false)
        assertAgrees(d, 501f, expectedOnStage = false)
    }

    @Test
    fun `an instantaneous build-out without a delay is on stage at the step's first frame`() {
        val d = doc(Build.Exit(beat = 1, effect = "dissolve", durationMs = 0))
        assertAgrees(d, 0f, expectedOnStage = true)
        assertAgrees(d, 1f, expectedOnStage = false)
    }

    private fun rest(beat: Int) = DeckClock(DocSegment.Rest("s0", beat), t = 0f, effMs = 0f)

    /** Mid-step from [fromBeat] to the next one, at [t] ms. */
    private fun playing(fromBeat: Int, t: Float) = DeckClock(DocSegment.Beat("s0", fromBeat), t = t, effMs = 2000f)

    @Test
    fun `a node is off stage before its build-in and on stage from its start`() {
        val d = doc(Build.Enter(beat = 1, effect = "dissolve", delayMs = 400, durationMs = 400))
        assertFalse(onStage(d, rest(0)), "resting on the step before the build-in")
        assertFalse(onStage(d, playing(0, 200f)), "playhead before the delayed build-in starts")
        assertTrue(onStage(d, playing(0, 600f)), "during the build-in")
        assertTrue(onStage(d, playing(0, 1000f)), "after the build-in")
        assertTrue(onStage(d, rest(1)), "resting on the build-in's step")
    }

    @Test
    fun `a node stays on stage while its build-out plays and is off once it has finished`() {
        val d = doc(Build.Exit(beat = 1, effect = "dissolve", durationMs = 400))
        assertTrue(onStage(d, rest(0)))
        assertTrue(onStage(d, playing(0, 200f)), "during the build-out")
        assertFalse(onStage(d, playing(0, 400f)), "the build-out has finished")
        assertFalse(onStage(d, rest(1)), "resting after the build-out")
        assertFalse(onStage(d, rest(2)), "later steps")
    }

    @Test
    fun `a node that exits and comes back is on stage again once the second build-in starts`() {
        // A node with any build-in is hidden before its first one, so it enters on the first step.
        val d = doc(
            Build.Enter(beat = 0, effect = "appear"),
            Build.Exit(beat = 1, effect = "dissolve", durationMs = 300),
            Build.Enter(beat = 1, effect = "dissolve", delayMs = 500, durationMs = 300),
        )
        assertTrue(onStage(d, playing(0, 100f)))
        assertFalse(onStage(d, playing(0, 400f)), "between the build-out and the build-in")
        assertTrue(onStage(d, playing(0, 900f)), "the second build-in has started")
        assertTrue(onStage(d, rest(1)))
    }

    @Test
    fun `opacity does not decide on stage`() {
        // On stage but fully transparent: Studio keeps it interactive and dims its outline instead.
        val transparent = doc(opacity = 0.0)
        assertTrue(onStage(transparent, rest(0)))
        // Off stage at the start of a build-in whose first frame is fully opaque (a move-in from off screen).
        val flyIn = doc(Build.Enter(beat = 1, effect = "moveIn", delayMs = 300, durationMs = 400))
        assertFalse(onStage(flyIn, playing(0, 100f)))
    }

    @Test
    fun `a node with a build-in on the first step is off stage before the slide enters`() {
        val d = doc(Build.Enter(beat = 0, effect = "dissolve", delayMs = 200, durationMs = 400))
        assertFalse(onStage(d, DeckClock(DocSegment.AtStart("s0"), t = 0f, effMs = 0f), planBeat = 0))
        assertFalse(onStage(d, DeckClock(DocSegment.Entrance("s0"), t = 100f, effMs = 600f), planBeat = 0))
        assertTrue(onStage(d, DeckClock(DocSegment.Entrance("s0"), t = 300f, effMs = 600f), planBeat = 0))
        assertTrue(onStage(d, rest(0)))
    }

    @Test
    fun `during a Magic Move with per element timing, on stage follows the builds, not the element's move`() {
        fun box(id: String, x: Double, vararg builds: Build) =
            NodeSpec(id = id, frame = FrameSpec(x, 100.0, 200.0, 100.0), shape = ShapePayload(geometry = ShapeGeometry.Rect), builds = builds.toList())
        val transition = TransitionSpec(
            type = TransitionType.MagicMove,
            durationMs = 600,
            stagger = Stagger(manual = mapOf("mover" to 300)),
            elements = mapOf("mover" to MagicMoveElementSpec(durationMs = 900)),
        )
        val d = DeckDocument(
            format = CURRENT_DECK_FORMAT_VERSION,
            id = "magic-move-on-stage",
            defaultTheme = "t",
            themes = mapOf("t" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(id = "a", transition = transition, nodes = listOf(box("mover", 100.0))),
                SlideSpec(id = "b", nodes = listOf(box("mover", 900.0), box("late", 400.0, Build.Enter(beat = 0, effect = "dissolve", durationMs = 300)))),
            ),
        )
        val plan = SegmentPlanner.planTransition(d, "a", "b")
        val b = d.slides[1]
        fun onStageAt(id: String, t: Float) = DocumentMotionEvaluator.evaluateNode(
            rawNode = b.nodes.single { it.id == id },
            slide = b,
            clock = DeckClock(DocSegment.Cross("a", "b"), t = t, effMs = plan.segmentMs.toFloat()),
            segmentPlan = plan,
            stageSize = stage,
            densityValue = 1f,
            colorResolver = DocumentColorResolver(themeSpec = d.themes["t"], baseTheme = resolveDeckTheme(d, "t")),
            reducedMotion = false,
        ).isOnStage
        // The element's own delay (300 ms) and duration (900 ms) only shape its move: it is on stage throughout.
        for (t in listOf(0f, 299f, 300f, 800f, 1200f)) assertTrue(onStageAt("mover", t), "mover at $t ms")
        // A destination node that builds in on Build 0 is not on stage until that build-in starts.
        for (t in listOf(0f, 600f, 1200f)) assertFalse(onStageAt("late", t), "late at $t ms")
    }
}
