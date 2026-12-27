package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Size
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.CURRENT_DECK_FORMAT_VERSION
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MorphDigits
import dev.sebastiano.ciacola.document.MotionChannelSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.text.v2.MagicTextV2TestSupport
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Builds with `fps`: what they draw between their first and their last moment. */
class SteppedMotionTest {

    /** Motion paths are measured with Skia. Until its library is loaded, every path is empty. */
    @BeforeTest
    fun loadSkia() = MagicTextV2TestSupport.ensureComposeRegistered()

    private fun doc(vararg nodes: NodeSpec) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "stepped-motion",
        stage = compactStage(),
        defaultTheme = "t",
        themes = mapOf("t" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(SlideSpec(id = "s0", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes.toList())),
    )

    private fun box(vararg builds: Build, id: String = "n") = NodeSpec(
        id = id,
        frame = FrameSpec(20.0, 20.0, 80.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#38BDF8")),
        builds = builds.toList(),
    )

    private fun text(vararg builds: Build) = NodeSpec(
        id = "n",
        frame = FrameSpec(20.0, 20.0, 360.0, 80.0),
        text = TextPayload(value = RichTextValue.Plain("one two"), size = 40.0),
        builds = builds.toList(),
    )

    private fun setFrameX(x: Int): JsonObject = buildJsonObject { put("frame", buildJsonObject { put("x", x) }) }

    /** Moves 200 px in a second, so 5 frames per second gives steps of 40 px. */
    private fun move(fps: Int?, path: String? = null) =
        Build.Change(beat = 1, set = setFrameX(220), path = path, durationMs = 1000, curve = Curve.Linear, fps = fps)

    private fun evaluate(node: NodeSpec, clock: DeckClock, heldMs: Float? = null): EvaluatedNodeFrame {
        val d = doc(node)
        val plan = SegmentPlanner.planSegment(d, "s0", beat = 1)
        return DocumentMotionEvaluator.evaluateNode(
            rawNode = node,
            slide = d.slides.single(),
            clock = clock,
            segmentPlan = plan,
            stageSize = Size(400f, 240f),
            densityValue = 1f,
            colorResolver = DocumentColorResolver(themeSpec = d.themes["t"], baseTheme = resolveDeckTheme(d, "t")),
            reducedMotion = false,
            heldLoop = heldMs?.let { HeldLoop(plan, plan.segmentMs + it) },
        )
    }

    private fun during(node: NodeSpec, t: Float) = evaluate(node, DeckClock(DocSegment.Beat("s0", 0), t = t, effMs = 5000f))

    // ── Values ──────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a move holds each place for one step`() {
        fun x(t: Float) = during(box(move(fps = 5)), t).resolvedNode.frame!!.x!!
        assertEquals(20.0, x(150f), 0.1)
        assertEquals(60.0, x(210f), 0.1)
        assertEquals(60.0, x(390f), 0.1)
        assertEquals(100.0, x(410f), 0.1)
        assertEquals(220.0, x(1000f), 0.1)
    }

    @Test
    fun `a motion path holds each place for one step`() {
        fun x(t: Float) = during(box(move(fps = 5, path = "M 0 0 L 200 0")), t).motionPathDelta.x
        assertEquals(40f, x(390f), 0.5f)
        assertEquals(80f, x(410f), 0.5f)
    }

    @Test
    fun `children that come in one by one change at the same moments`() {
        val group = NodeSpec(
            id = "n",
            frame = FrameSpec(0.0, 0.0, 300.0, 100.0),
            stack = ContainerPayload(children = listOf(box(id = "a"), box(id = "b"))),
            builds = listOf(
                Build.Enter(
                    beat = 1, effect = "dissolve", by = DeliveryBy.Child, stagger = Stagger(ms = 150), durationMs = 1000, curve = Curve.Linear, fps = 5,
                ),
            ),
        )
        fun alphas(t: Float) = during(group, t).childDeliveries.let { c -> listOf("a", "b").map { c.getValue(it).layerState.alpha } }
        // `b` starts at 150 ms, between two steps, but it waits for the step at 200 ms as everything else.
        assertEquals(0f, alphas(190f)[1])
        assertEquals(alphas(210f), alphas(390f))
        assertTrue(alphas(210f)[1] > 0f)
        val (before, after) = alphas(390f) to alphas(410f)
        for (i in 0..1) assertTrue(after[i] > before[i], "child $i: $before then $after")
        assertEquals(listOf(1f, 1f), alphas(1150f))
    }

    @Test
    fun `a child that appears at once does not wait for the next step`() {
        val group = NodeSpec(
            id = "n",
            frame = FrameSpec(0.0, 0.0, 300.0, 100.0),
            stack = ContainerPayload(children = listOf(box(id = "a"), box(id = "b"))),
            builds = listOf(Build.Enter(beat = 1, effect = "appear", by = DeliveryBy.Child, stagger = Stagger(ms = 300), durationMs = 0, fps = 5)),
        )
        assertEquals(1f, during(group, 20f).childDeliveries.getValue("a").layerState.alpha)
        assertEquals(0f, during(group, 290f).childDeliveries.getValue("b").layerState.alpha)
    }

    @Test
    fun `a loop with autoReverse moves in steps while its step is held`() {
        val spin = Build.Emphasis(
            beat = 1,
            effect = "spin",
            durationMs = 1000,
            repeat = BuildRepeat.Loop,
            autoReverse = true,
            channels = mapOf("rotation" to MotionChannelSpec(curve = Curve.Linear)),
            fps = 5,
        )
        val rest = DeckClock(DocSegment.Rest("s0", 1), 0f, 0f)
        // One iteration, forward and back, is 2000 ms, and the hold goes on from there.
        fun rotation(heldMs: Float) = evaluate(box(spin), rest, heldMs).layerState.rotationZ
        assertEquals(72f, rotation(210f), 0.1f)
        assertEquals(72f, rotation(390f), 0.1f)
        assertEquals(144f, rotation(410f), 0.1f)
        assertEquals(288f, rotation(1210f), 0.1f)
        assertEquals(288f, rotation(1390f), 0.1f)
        assertEquals(216f, rotation(1410f), 0.1f)
    }

    @Test
    fun `text pieces and text morphs get the time of the step`() {
        val words = Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Word, stagger = Stagger(ms = 100), durationMs = 900, delayMs = 50, fps = 5)
        fun build(t: Float) = assertIs<DocumentTextRenderState.Build>(during(text(words), t).textState)
        assertEquals(200f, build(300f).elapsedMs, 0.01f)
        assertEquals(400f, build(460f).elapsedMs, 0.01f)
        assertTrue(build(20f).elapsedMs < 0f, "the build is still in its delay")

        val morph = Build.Change(beat = 1, set = newText("two one"), durationMs = 1000, fps = 5)
        fun morph(t: Float) = assertIs<DocumentTextRenderState.Morph>(during(text(morph), t).textState)
        assertEquals(200f, morph(390f).elapsedMs, 0.01f)
        assertEquals(400f, morph(410f).elapsedMs, 0.01f)
    }

    private fun newText(value: String) = buildJsonObject { put("text", buildJsonObject { put("value", value) }) }

    // ── Pictures ────────────────────────────────────────────────────────────────────────────────

    /** Each node has a build of one second. The words come in over the whole second, so that every step shows a change. */
    private fun pictures(fps: Int?) = mapOf(
        "move" to box(move(fps)),
        "wipe" to box(Build.Enter(beat = 1, effect = "wipe", durationMs = 1000, curve = Curve.Linear, fps = fps)),
        "exit" to box(Build.Exit(beat = 1, effect = "dissolve", durationMs = 1000, curve = Curve.Linear, fps = fps)),
        "words" to text(
            Build.Enter(
                beat = 1, effect = "fadeMove", by = DeliveryBy.Word, stagger = Stagger(ms = 200), durationMs = 800, curve = Curve.Linear, fps = fps,
            ),
        ),
        "morph" to text(Build.Change(beat = 1, set = newText("two one"), durationMs = 1000, curve = Curve.Linear, fps = fps)),
        "counter" to text(
            Build.Change(
                beat = 1, set = newText("60"), morph = TextMorphSpec(digits = MorphDigits.Odometer), durationMs = 1000, curve = Curve.Linear, fps = fps,
            ),
        ).let { it.copy(text = it.text!!.copy(value = RichTextValue.Plain("10"))) },
    )

    @Test
    fun `two times in one step give the same picture and two steps do not`() {
        for ((name, node) in pictures(fps = 5)) {
            DocumentStageHarness(doc(node)).use { h ->
                val step = h.valueStateIndex(0, 0)
                val early = h.seekSegment(step, 0.45f)
                val late = h.seekSegment(step, 0.55f)
                val next = h.seekSegment(step, 0.65f)
                assertFramesEqual(early, late, "$name: one step")
                assertNotEquals(0, diffFrames(late, next).differingPixels, "$name: the next step")
                // Scrubbing backward gives the same pictures.
                assertFramesEqual(late, h.seekSegment(step, 0.5f), "$name: scrubbed back")
            }
        }
    }

    /** A guard for the test above: without `fps`, the same two times look different. */
    @Test
    fun `smooth builds differ between the same two times`() {
        for ((name, node) in pictures(fps = null)) {
            DocumentStageHarness(doc(node)).use { h ->
                val step = h.valueStateIndex(0, 0)
                assertNotEquals(0, diffFrames(h.seekSegment(step, 0.45f), h.seekSegment(step, 0.55f)).differingPixels, name)
            }
        }
    }

    @Test
    fun `backward play shows the pictures of forward play`() {
        for (name in listOf("move", "words", "morph", "counter")) {
            DocumentStageHarness(doc(pictures(fps = 5).getValue(name))).use { h ->
                val times = listOf(0.3f, 0.5f, 0.7f)
                val forward = times.associateWith { h.seekSegment(h.valueStateIndex(0, 0), it) }
                h.jumpAndSettle(Storyboard.Index(0, 1))
                val (backward, _) = h.advanceAndCaptureMultiple(AdvanceDirection.Backward, times)
                for (t in times) assertFramesEqual(forward.getValue(t), backward.getValue(t), "$name at $t")
            }
        }
    }

    // ── Motion check ────────────────────────────────────────────────────────────────────────────

    @Test
    fun `the motion check does not report steps`() {
        val builds = listOf(
            move(fps = 5),
            Build.Enter(beat = 1, effect = "zoom", durationMs = 1000, fps = 3),
            Build.Exit(beat = 1, effect = "dissolve", durationMs = 1000, fps = 2),
            Build.Emphasis(beat = 1, effect = "bounce", durationMs = 1000, repeat = BuildRepeat.Loop, fps = 6),
        )
        for (build in builds) assertEquals(emptyList(), auditDocumentMotion(doc(box(build))), "$build")
    }

    @Test
    fun `the motion check still finds a real jump in a stepped build and beside it`() {
        // The path ends 100 px before the frame.
        val jumps = move(fps = 5, path = "M 0 0 L 100 0")
        assertEquals("n", auditDocumentMotion(doc(box(jumps))).single().elementId)
        val findings = auditDocumentMotion(doc(box(move(fps = 5)), box(jumps.copy(fps = null), id = "other")))
        assertEquals(listOf<String?>("other"), findings.map { it.elementId })
    }
}
