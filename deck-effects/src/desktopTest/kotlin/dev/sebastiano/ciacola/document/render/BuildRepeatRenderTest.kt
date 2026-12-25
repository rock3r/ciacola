package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.CURRENT_DECK_FORMAT_VERSION
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.effects.v2.CurveV2
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Repeated and looping emphasis builds through the document evaluator. */
class BuildRepeatRenderTest {

    private val eps = 1e-3f
    private val stage = Size(400f, 240f)

    private fun doc(build: Build.Emphasis, text: Boolean = false) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "repeat-render",
        defaultTheme = "t",
        themes = mapOf("t" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    if (text) {
                        NodeSpec(id = "n", frame = FrameSpec(0.0, 0.0, 300.0, 80.0), text = TextPayload(value = RichTextValue.Plain("one two")), builds = listOf(build))
                    } else {
                        NodeSpec(id = "n", frame = FrameSpec(0.0, 0.0, 80.0, 40.0), shape = ShapePayload(geometry = ShapeGeometry.Rect), builds = listOf(build))
                    },
                ),
            ),
        ),
    )

    private fun pulse(repeat: BuildRepeat? = null, autoReverse: Boolean = false, by: DeliveryBy = DeliveryBy.Whole) = Build.Emphasis(
        beat = 1,
        effect = "pulse",
        // A 0.4 swell peaks at scale 1.4 halfway through each forward pass.
        args = mapOf("amount" to kotlinx.serialization.json.JsonPrimitive(0.4)),
        durationMs = 400,
        by = by,
        stagger = if (by == DeliveryBy.Whole) null else Stagger(ms = 100),
        repeat = repeat,
        autoReverse = autoReverse,
    )

    private fun evaluate(d: DeckDocument, clock: DeckClock, heldLoop: HeldLoop? = null, reducedMotion: Boolean = false): EvaluatedNodeFrame {
        val slide = d.slides.single()
        val colorResolver = DocumentColorResolver(themeSpec = d.themes["t"], baseTheme = resolveDeckTheme(d, "t"))
        return DocumentMotionEvaluator.evaluateNode(
            rawNode = slide.nodes.single(),
            slide = slide,
            clock = clock,
            segmentPlan = SegmentPlanner.planSegment(d, "s0", beat = 1, reducedMotion = reducedMotion),
            stageSize = stage,
            densityValue = 1f,
            colorResolver = colorResolver,
            reducedMotion = reducedMotion,
            heldLoop = heldLoop,
        )
    }

    private fun scaleAt(d: DeckDocument, t: Float, effMs: Float = 2000f): Float =
        evaluate(d, DeckClock(DocSegment.Beat("s0", 0), t = t, effMs = effMs)).layerState.scaleX

    @Test
    fun `counted repeats peak in every iteration and end at rest`() {
        val d = doc(pulse(repeat = BuildRepeat.Count(3)))
        for (iteration in 0 until 3) {
            assertEquals(1.4f, scaleAt(d, iteration * 400f + 200f), eps)
            assertEquals(1f, scaleAt(d, iteration * 400f + 399.9f), 0.01f)
        }
        assertEquals(1f, scaleAt(d, 1200f), eps)
        assertEquals(1f, scaleAt(d, 1900f), eps)
    }

    @Test
    fun `autoReverse mirrors each pass back`() {
        // A spin makes the direction visible: forward turns up to 360, the reverse turns back down.
        val spin = Build.Emphasis(beat = 1, effect = "spin", durationMs = 400, repeat = BuildRepeat.Count(1), autoReverse = true,
            channels = mapOf("rotation" to dev.sebastiano.ciacola.document.MotionChannelSpec(curve = dev.sebastiano.ciacola.document.Curve.Linear)))
        val d = doc(spin)
        fun rotation(t: Float) = evaluate(d, DeckClock(DocSegment.Beat("s0", 0), t = t, effMs = 800f)).layerState.rotationZ
        assertEquals(90f, rotation(100f), 0.1f)
        assertEquals(270f, rotation(300f), 0.1f)
        assertEquals(270f, rotation(500f), 0.1f)
        assertEquals(90f, rotation(700f), 0.1f)
        assertEquals(0f, rotation(800f) % 360f, 0.1f)
    }

    @Test
    fun `progress is a pure function of time so scrubbing reproduces frames`() {
        val d = doc(pulse(repeat = BuildRepeat.Count(4), autoReverse = true))
        val times = listOf(0f, 130f, 410f, 777f, 1555f, 3199f, 3200f)
        val forward = times.map { evaluate(d, DeckClock(DocSegment.Beat("s0", 0), it, 3200f)).layerState }
        val backward = times.reversed().map { evaluate(d, DeckClock(DocSegment.Beat("s0", 0), it, 3200f)).layerState }.reversed()
        assertEquals(forward, backward)
        assertEquals(forward, times.map { evaluate(d, DeckClock(DocSegment.Beat("s0", 0), it, 3200f)).layerState })
    }

    @Test
    fun `a loop keeps playing past one iteration while the segment runs`() {
        val d = doc(pulse(repeat = BuildRepeat.Loop))
        assertEquals(400, SegmentPlanner.planSegment(d, "s0", beat = 1).segmentMs)
        assertEquals(1.4f, scaleAt(d, 200f), eps)
        assertEquals(1.4f, scaleAt(d, 1000f), eps)
    }

    @Test
    fun `a held beat keeps its loop playing and settles without one`() {
        val d = doc(pulse(repeat = BuildRepeat.Loop))
        val plan = SegmentPlanner.planSegment(d, "s0", beat = 1)
        val rest = DeckClock(DocSegment.Rest("s0", 1), 0f, 0f)
        assertEquals(1f, evaluate(d, rest).layerState.scaleX, eps)
        // Held 200 ms past the segment's end: halfway into the next iteration.
        val held = evaluate(d, rest, HeldLoop(plan, plan.segmentMs + 200f)).layerState
        assertEquals(1.4f, held.scaleX, eps)
        assertEquals(held, evaluate(d, rest, HeldLoop(plan, plan.segmentMs + 200f)).layerState)
        // Reduced motion never loops.
        assertTrue(evaluate(d, rest, HeldLoop(plan, plan.segmentMs + 200f), reducedMotion = true).layerState.isIdentity)
        // Counted repeats do not replay on a held beat.
        val counted = doc(pulse(repeat = BuildRepeat.Count(2)))
        val countedPlan = SegmentPlanner.planSegment(counted, "s0", beat = 1)
        assertEquals(1f, evaluate(counted, rest, HeldLoop(countedPlan, 1000f)).layerState.scaleX, eps)
    }

    @Test
    fun `held loops are only offered when the slide loops on the resting beat`() {
        val d = doc(pulse(repeat = BuildRepeat.Loop))
        val slide = d.slides.single()
        val plan = SegmentPlanner.planSegment(d, "s0", beat = 1)
        fun held(segment: DocSegment, ms: Long?) = heldLoopFor(slide, segment, reducedMotion = false, heldMillis = { ms }, planForBeat = { plan })
        assertEquals(HeldLoop(plan, plan.segmentMs + 250f), held(DocSegment.Rest("s0", 1), 250L))
        assertNull(held(DocSegment.Rest("s0", 0), 250L))
        assertNull(held(DocSegment.Rest("s0", 1), null))
        assertNull(held(DocSegment.Beat("s0", 0), 250L))
        assertNull(heldLoopFor(slide, DocSegment.Rest("s0", 1), reducedMotion = true, heldMillis = { 250L }, planForBeat = { plan }))
    }

    @Test
    fun `text pieces get a folded curve and a loop's long schedule`() {
        val counted = evaluate(doc(pulse(repeat = BuildRepeat.Count(2), autoReverse = true, by = DeliveryBy.Word), text = true), DeckClock(DocSegment.Beat("s0", 0), 300f, 2000f))
        val build = assertIs<DocumentTextRenderState.Build>(counted.textState)
        val curve = assertIs<CurveV2.Repeat>(build.curve)
        assertEquals(4, curve.passes)
        assertTrue(curve.autoReverse)
        assertEquals(100 + 1600, build.totalDurationMs)

        val loop = evaluate(doc(pulse(repeat = BuildRepeat.Loop, by = DeliveryBy.Word), text = true), DeckClock(DocSegment.Beat("s0", 0), 300f, 500f))
        val loopBuild = assertIs<DocumentTextRenderState.Build>(loop.textState)
        val schedule = assertNotNull(loopBuild.schedule)
        assertTrue(schedule.slots.all { it.durationMs >= 3_600_000 })
        assertEquals(300f, loopBuild.elapsedMs)
    }

    @Test
    fun `a letter effect loops on whole text while the beat is held`() {
        val bounce = Build.Emphasis(beat = 1, effect = "bounce", durationMs = 900, repeat = BuildRepeat.Loop)
        val d = doc(bounce, text = true)
        val plan = SegmentPlanner.planSegment(d, "s0", beat = 1)
        fun passProgressAt(timeMs: Float): Float {
            val held = evaluate(d, DeckClock(DocSegment.Rest("s0", 1), 0f, 0f), HeldLoop(plan, timeMs))
            val build = assertIs<DocumentTextRenderState.Build>(held.textState)
            assertEquals(timeMs, build.elapsedMs, "the loop must not stop")
            return assertIs<CurveV2.Repeat>(build.curve).fold(build.elapsedMs / build.totalDurationMs)
        }
        assertEquals(0.5f, passProgressAt(450f), 0.01f)
        assertEquals(0.5f, passProgressAt(1350f), 0.01f)
        assertEquals(0.25f, passProgressAt(9225f), 0.01f)
    }

    @Test
    fun `the repeat curve eases each pass and mirrors reverse passes`() {
        val linear = CurveV2.Repeat(inner = null, passes = 4, autoReverse = true)
        assertEquals(0.5f, linear.sample(0.125f), eps)
        assertEquals(0.5f, linear.sample(0.375f), eps)
        assertEquals(0.8f, linear.sample(0.3f), eps)
        assertEquals(0f, linear.sample(1f), eps)
        val eased = CurveV2.Repeat(inner = CurveV2.EaseInOut, passes = 2, autoReverse = false)
        assertEquals(CurveV2.EaseInOut.sample(0.3f, 500f), eased.sample(0.15f, 1000f), eps)
        assertEquals(CurveV2.EaseInOut.sample(0.3f, 500f), eased.sample(0.65f, 1000f), eps)
        assertEquals(1f, eased.sample(1f), eps)
    }

    @Test
    fun `repeat curves fold effects that ignore curves`() {
        val repeat = CurveV2.Repeat(inner = null, passes = 3, autoReverse = true)
        val ctx = dev.sebastiano.ciacola.effects.v2.EffectEvalContext()
        fun jiggle(p: Float, curve: CurveV2?) = dev.sebastiano.ciacola.effects.v2.BuildEffects.evaluateLayer(
            "jiggle",
            dev.sebastiano.ciacola.effects.v2.EffectBuildKind.Emphasis,
            p,
            ctx,
            curve = curve,
        )
        // Pass 1 forward, pass 2 mirrored, pass 3 forward again.
        fun same(single: Float, repeated: Float) {
            val a = jiggle(single, null)
            val b = jiggle(repeated, repeat)
            assertEquals(a.rotationZ, b.rotationZ, eps, "rotation at $repeated")
            assertEquals(a.translationX, b.translationX, eps, "offset at $repeated")
        }
        same(0.3f, 0.1f)
        same(0.7f, 0.4333333f)
        same(0.3f, 0.7666667f)
        assertTrue(jiggle(0.1f, repeat).rotationZ != 0f, "the jiggle moves mid-pass")
        assertEquals(0.3f, repeat.fold(0.1f), eps)
        assertEquals(0.7f, repeat.fold(0.4333333f), eps)
    }
}
