package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CURRENT_DECK_FORMAT_VERSION
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * An enter chained to an exit on one step writes the same single-value slots (each child's
 * delivery for `by: child`, the path trim for `lineDraw`). The exit, before it starts, must not
 * replace the enter that is still playing, on step 0 and on later steps alike.
 */
class ChainedBuildSlotRenderTest {

    private val stage = Size(1920f, 1080f)

    private fun doc(node: NodeSpec) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "chained-slots",
        defaultTheme = "t",
        themes = mapOf("t" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(SlideSpec(id = "s0", beats = List(3) { BeatSpec() }, nodes = listOf(node))),
    )

    private fun box(id: String, x: Double) = NodeSpec(
        id = id,
        frame = FrameSpec(x, 0.0, 100.0, 100.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
    )

    private fun container(beat: Int) = NodeSpec(
        id = "n",
        frame = FrameSpec(100.0, 100.0, 400.0, 100.0),
        row = ContainerPayload(children = listOf(box("a", 0.0), box("b", 200.0))),
        builds = listOf(
            Build.Enter(beat = beat, effect = "dissolve", by = DeliveryBy.Child, durationMs = 400, id = "in"),
            Build.Exit(beat = beat, effect = "dissolve", by = DeliveryBy.Child, durationMs = 400, after = "n#in"),
            Build.Enter(beat = 2, effect = "dissolve", durationMs = 400),
        ),
    )

    private fun line(beat: Int) = NodeSpec(
        id = "n",
        frame = FrameSpec(100.0, 100.0, 400.0, 100.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = listOf(
            Build.Enter(beat = beat, effect = "lineDraw", durationMs = 400, id = "in"),
            Build.Exit(beat = beat, effect = "lineDraw", durationMs = 400, after = "n#in"),
            Build.Enter(beat = 2, effect = "dissolve", durationMs = 400),
        ),
    )

    private fun frame(d: DeckDocument, clock: DeckClock, planBeat: Int): EvaluatedNodeFrame {
        val slide = d.slides.single()
        return DocumentMotionEvaluator.evaluateNode(
            rawNode = slide.nodes.single(),
            slide = slide,
            clock = clock,
            segmentPlan = SegmentPlanner.planSegment(d, "s0", beat = planBeat),
            stageSize = stage,
            densityValue = 1f,
            colorResolver = DocumentColorResolver(themeSpec = d.themes["t"], baseTheme = resolveDeckTheme(d, "t")),
            reducedMotion = false,
        )
    }

    /** The clock partway through the step that plays [beat]'s builds. */
    private fun playing(beat: Int, t: Float) =
        DeckClock(if (beat == 0) DocSegment.Entrance("s0") else DocSegment.Beat("s0", fromBeat = beat - 1), t = t, effMs = 1000f)

    private fun assertHiddenAtRest(d: DeckDocument, beat: Int) {
        val rest = frame(d, DeckClock(DocSegment.Rest("s0", beat), t = 0f, effMs = 0f), planBeat = beat)
        assertTrue(rest.isEffectivelyHidden || rest.layerState.alpha == 0f, "hidden at rest after step $beat")
    }

    private fun assertChildrenRevealChained(beat: Int) {
        val d = doc(container(beat))
        val mid = frame(d, playing(beat, 200f), planBeat = beat)
        for (child in listOf("a", "b")) {
            val alpha = assertNotNull(mid.childDeliveries[child], "child $child delivery").layerState.alpha
            assertTrue(alpha > 0.05f && alpha < 0.95f, "child $child is mid-reveal partway through the enter on step $beat: $alpha")
        }
        val exiting = assertNotNull(frame(d, playing(beat, 600f), planBeat = beat).childDeliveries["a"]).layerState.alpha
        assertTrue(exiting > 0.05f && exiting < 0.95f, "child a fades out during the exit on step $beat: $exiting")
        assertHiddenAtRest(d, beat)
    }

    private fun assertLineDrawsChained(beat: Int) {
        val d = doc(line(beat))
        val drawn = assertNotNull(frame(d, playing(beat, 200f), planBeat = beat).pathTrim, "path trim mid-enter").visibleFraction
        assertTrue(drawn > 0.05f && drawn < 0.95f, "partly drawn partway through the enter on step $beat: $drawn")
        val erasing = assertNotNull(frame(d, playing(beat, 600f), planBeat = beat).pathTrim, "path trim mid-exit").visibleFraction
        assertTrue(erasing > 0.05f && erasing < 0.95f, "partly erased partway through the exit on step $beat: $erasing")
        assertHiddenAtRest(d, beat)
    }

    @Test
    fun `by-child enter chained to a by-child exit on step 0 reveals each child`() = assertChildrenRevealChained(beat = 0)

    @Test
    fun `by-child enter chained to a by-child exit on a later step reveals each child`() = assertChildrenRevealChained(beat = 1)

    @Test
    fun `lineDraw enter chained to a lineDraw exit on step 0 draws the path`() = assertLineDrawsChained(beat = 0)

    @Test
    fun `lineDraw enter chained to a lineDraw exit on a later step draws the path`() = assertLineDrawsChained(beat = 1)
}
