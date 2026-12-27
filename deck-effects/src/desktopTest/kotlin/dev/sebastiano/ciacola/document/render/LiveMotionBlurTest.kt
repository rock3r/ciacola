package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CURRENT_DECK_FORMAT_VERSION
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.text.v2.MagicTextV2TestSupport
import kotlin.math.abs
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The pictures of a deck with `motionBlur`. Each test compares them with the same deck without it. The
 * box moves 1 px in a millisecond and the shutter is open for 16.7 ms, so the blur is about 17 px long.
 */
class LiveMotionBlurTest {

    @BeforeTest
    fun loadSkia() = MagicTextV2TestSupport.ensureComposeRegistered()

    private fun slide(id: String, vararg nodes: NodeSpec, transition: TransitionSpec? = null) = SlideSpec(
        id = id,
        background = Fill.Solid("#000000"),
        beats = listOf(BeatSpec(), BeatSpec()),
        nodes = nodes.toList(),
        transition = transition,
    )

    private fun doc(blur: Double?, vararg slides: SlideSpec) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "live-motion-blur",
        stage = compactStage(),
        defaultTheme = "t",
        themes = mapOf("t" to DeckThemeSpec(preset = "stageDark")),
        motionBlur = blur,
        slides = slides.toList(),
    )

    private fun box(vararg builds: Build, id: String = "n", x: Double = 20.0, y: Double = 20.0, color: String = "#38BDF8") = NodeSpec(
        id = id,
        frame = FrameSpec(x, y, 80.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid(color)),
        builds = builds.toList(),
    )

    /** From x = 20 to x = 220: half way, the box covers 120..200 and its blur reaches 8 px further. */
    private fun move(durationMs: Int = 200, fps: Int? = null, toX: Int = 220) = Build.Change(
        beat = 1,
        set = buildJsonObject { put("frame", buildJsonObject { put("x", toX) }) },
        durationMs = durationMs,
        curve = Curve.Linear,
        fps = fps,
    )

    private fun withHarness(
        doc: DeckDocument,
        purpose: RenderPurpose = RenderPurpose.Present,
        reducedMotion: Boolean? = null,
        liveMotionBlur: Boolean = true,
        scale: Float = 1f,
        block: DocumentStageHarness.() -> Unit,
    ) = DocumentStageHarness(
        initialDocument = doc,
        initialConfig = DocumentRenderConfig(
            baseDensity = 1f,
            fontsDir = bundledFontsDirPath(),
            reducedMotion = reducedMotion,
            liveMotionBlur = liveMotionBlur,
        ),
        purpose = purpose,
        stageScale = scale,
    ).use(block)

    /** The step of [node] at [fraction], and how often a blur was drawn for it. */
    private fun frameOf(
        blur: Double?,
        node: NodeSpec,
        fraction: Float = 0.5f,
        purpose: RenderPurpose = RenderPurpose.Present,
        reducedMotion: Boolean? = null,
        liveMotionBlur: Boolean = true,
        scale: Float = 1f,
    ): Pair<RenderedFrame, Long> {
        lateinit var frame: RenderedFrame
        val before = motionBlursDrawn.get()
        withHarness(doc(blur, slide("s0", node)), purpose, reducedMotion, liveMotionBlur, scale) {
            frame = seekSegment(valueStateIndex(0, 0), fraction)
        }
        return frame to motionBlursDrawn.get() - before
    }

    private fun assertPixel(expected: RenderedFrame, actual: RenderedFrame, x: Int, y: Int, tolerance: Int = 2) {
        val (e, a) = expected.pixelRgba(x, y).toList() to actual.pixelRgba(x, y).toList()
        assertTrue(e.zip(a).all { (p, q) -> abs(p - q) <= tolerance }, "($x, $y): $e, but it is $a")
    }

    private fun assertOtherPixel(expected: RenderedFrame, actual: RenderedFrame, x: Int, y: Int) {
        val (e, a) = expected.pixelRgba(x, y).toList() to actual.pixelRgba(x, y).toList()
        assertTrue(e.zip(a).any { (p, q) -> abs(p - q) > 10 }, "($x, $y) is $a with and without the blur")
    }

    private fun assertSharp(node: NodeSpec, fraction: Float, message: String) {
        val (sharp, _) = frameOf(null, node, fraction)
        val (blurred, count) = frameOf(1.0, node, fraction)
        assertFramesEqual(sharp, blurred, "$message at $fraction", tolerance = 0)
        assertEquals(0L, count, "$message at $fraction: no effect at all")
    }

    // ── Elements ────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a moving box is blurred along its way and sharp across it`() {
        val (sharp, _) = frameOf(null, box(move()))
        val (blurred, count) = frameOf(1.0, box(move()))
        assertTrue(count > 0)
        // Outside and inside of the left and the right edge.
        for (x in listOf(117, 122, 197, 202)) assertOtherPixel(sharp, blurred, x, 40)
        // Not further than the blur.
        for (x in listOf(108, 132, 187, 212)) assertPixel(sharp, blurred, x, 40)
        // The top and the bottom edge.
        for (y in listOf(18, 19, 20, 21, 58, 59, 60, 61)) assertPixel(sharp, blurred, 160, y)
    }

    @Test
    fun `a longer shutter gives a longer blur`() {
        val (short, _) = frameOf(0.5, box(move()))
        val (long, _) = frameOf(1.0, box(move()))
        assertOtherPixel(short, long, 115, 40)
    }

    @Test
    fun `at rest nothing is drawn in another way`() {
        val frames = listOf(null, 1.0).map { blur ->
            val before = motionBlursDrawn.get()
            val out = ArrayList<RenderedFrame>()
            withHarness(doc(blur, slide("s0", box(move())))) {
                out += jumpAndSettle(Storyboard.Index(0, 0))
                out += jumpAndSettle(Storyboard.Index(0, 1))
            }
            assertEquals(0L, motionBlursDrawn.get() - before)
            out
        }
        for (i in 0..1) assertFramesEqual(frames[0][i], frames[1][i], "step $i", tolerance = 0)
    }

    @Test
    fun `reduced motion, still pictures and a mount without blur stay sharp`() {
        val node = box(move())
        assertEquals(0L, frameOf(1.0, node, reducedMotion = true).second, "reduced motion")
        assertEquals(0L, frameOf(1.0, node, purpose = RenderPurpose.Still).second, "a still picture")
        val (off, count) = frameOf(1.0, node, liveMotionBlur = false)
        assertEquals(0L, count, "a mount without blur")
        assertFramesEqual(frameOf(null, node).first, off, "a mount without blur", tolerance = 0)
    }

    @Test
    fun `a video of the deck looks like the show`() {
        val (live, _) = frameOf(1.0, box(move()))
        val (video, count) = frameOf(1.0, box(move()), purpose = RenderPurpose.Video)
        assertTrue(count > 0)
        assertFramesEqual(live, video)
    }

    @Test
    fun `a slow move stays sharp`() = assertSharp(box(move(durationMs = 4000)), 0.5f, "a slow move")

    @Test
    fun `a turn on the spot stays sharp`() =
        assertSharp(box(Build.Emphasis(beat = 1, effect = "spin", durationMs = 300)), 0.4f, "a turn")

    @Test
    fun `a build that moves in steps stays sharp, also when a step comes`() {
        // Steps of 50 ms: 0.25 and 0.5 are step edges.
        for (fraction in listOf(0.24f, 0.25f, 0.26f, 0.4f, 0.5f)) assertSharp(box(move(fps = 20)), fraction, "a stepped move")
    }

    @Test
    fun `the inside of a half transparent box keeps its colour`() {
        val node = box(move()).copy(opacity = 0.5)
        val (sharp, _) = frameOf(null, node)
        val (blurred, count) = frameOf(1.0, node)
        assertTrue(count > 0)
        for (x in 134..186 step 4) assertPixel(sharp, blurred, x, 40, tolerance = 1)
    }

    @Test
    fun `a box that crosses the edge of the stage does not fade there`() {
        // Half way, the box covers -40..40.
        val node = box(move(toX = 60), x = -140.0)
        val (sharp, _) = frameOf(null, node)
        val (blurred, _) = frameOf(1.0, node)
        for (x in listOf(0, 1, 5, 10)) assertPixel(sharp, blurred, x, 40)
        assertOtherPixel(sharp, blurred, 42, 40)
    }

    @Test
    fun `the blur works in the pixels of the screen, not of the slide`() {
        val (sharp, _) = frameOf(null, box(move()), scale = 2f)
        val (blurred, _) = frameOf(1.0, box(move()), scale = 2f)
        for (y in listOf(38, 39, 40, 41, 118, 119, 120, 121)) assertPixel(sharp, blurred, 320, y)
        assertOtherPixel(sharp, blurred, 234, 80)
    }

    // ── Containers ──────────────────────────────────────────────────────────────────────────────

    private fun group(vararg builds: Build, children: List<NodeSpec>) = NodeSpec(
        id = "g",
        frame = FrameSpec(20.0, 20.0, 80.0, 40.0),
        stack = ContainerPayload(children = children),
        builds = builds.toList(),
    )

    @Test
    fun `a child of a moving container is blurred once`() {
        val (alone, _) = frameOf(1.0, box(move()))
        val (inside, count) = frameOf(1.0, group(move(), children = listOf(box(x = 0.0, y = 0.0))))
        assertFramesEqual(alone, inside)
        assertTrue(count > 0)
    }

    @Test
    fun `a child that sticks out of a moving container is not cut`() {
        val far = box(x = 0.0, y = 160.0)
        val node = group(move(), children = listOf(far))
        val (sharp, _) = frameOf(null, node)
        val (blurred, _) = frameOf(1.0, node)
        assertPixel(sharp, blurred, 160, 200)
        assertOtherPixel(sharp, blurred, 117, 200)
    }

    @Test
    fun `children that come in one by one are blurred`() {
        val enter = Build.Enter(
            beat = 1, effect = "moveIn", by = DeliveryBy.Child, stagger = Stagger(ms = 50), durationMs = 200, curve = Curve.Linear,
        )
        val (_, count) = frameOf(1.0, group(enter, children = listOf(box(x = 0.0, y = 0.0))))
        assertTrue(count > 0)
    }

    @Test
    fun `an element that goes from one alignment to another is blurred like one with positions`() {
        val size = FrameSpec(w = 80.0, h = 40.0)
        fun aligned(change: Pair<String, String>?) = box(
            Build.Change(
                beat = 1,
                set = buildJsonObject {
                    if (change != null) put(change.first, change.second) else put("frame", buildJsonObject { put("x", 320); put("y", 0) })
                },
                durationMs = 320,
                curve = Curve.Linear,
            ),
        ).copy(frame = size, align = "topStart")
        // The stage is 400 wide, so the box goes from 0 to 320 in each of them.
        val (expected, _) = frameOf(1.0, box(move(durationMs = 320, toX = 320), x = 0.0, y = 0.0))
        for ((what, node) in listOf("to an alignment" to aligned("align" to "topEnd"), "to a position" to aligned(null))) {
            val (blurred, count) = frameOf(1.0, node)
            assertTrue(count > 0, what)
            assertFramesEqual(expected, blurred, what)
        }
    }

    /** [move] in a container that is [scale] times as large on the stage as in the deck file. */
    private fun scaled(scale: Double, durationMs: Int) = NodeSpec(
        id = "g",
        frame = FrameSpec(0.0, 0.0, 400 / scale, 240 / scale),
        scale = ScaleValue.Uniform(scale),
        origin = Vec2(0.0, 0.0),
        stack = ContainerPayload(
            children = listOf(
                box(
                    Build.Change(
                        beat = 1,
                        set = buildJsonObject { put("frame", buildJsonObject { put("x", 220 / scale) }) },
                        durationMs = durationMs,
                        curve = Curve.Linear,
                    ),
                ).copy(frame = FrameSpec(20 / scale, 20 / scale, 80 / scale, 40 / scale)),
            ),
        ),
    )

    @Test
    fun `the limits of the blur count on the stage, not in a scaled container`() {
        // 17 px on the stage, but less than one in the container.
        val (slow, count) = frameOf(1.0, scaled(20.0, durationMs = 200))
        assertTrue(count > 0)
        assertFramesEqual(frameOf(1.0, box(move())).first, slow, "a container 20 times as large")
        // 83 px on the stage, so the longest blur counts, but only 21 in the container.
        val (fast, _) = frameOf(1.0, scaled(4.0, durationMs = 40))
        assertFramesEqual(frameOf(1.0, box(move(durationMs = 40))).first, fast, "a fast move in a container 4 times as large")
    }

    // ── Time ────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `scrubbing back and playing backward show the same pictures`() {
        withHarness(doc(1.0, slide("s0", box(move())))) {
            val step = valueStateIndex(0, 0)
            val times = listOf(0.3f, 0.5f, 0.7f)
            val forward = times.associateWith { seekSegment(step, it) }
            assertNotEquals(0, diffFrames(forward.getValue(0.3f), forward.getValue(0.5f)).differingPixels)
            for (t in times.reversed()) assertFramesEqual(forward.getValue(t), seekSegment(step, t, rebuildScene = false), "back to $t", tolerance = 0)
            jumpAndSettle(Storyboard.Index(0, 1))
            val before = motionBlursDrawn.get()
            val exact = HashMap<Float, Float>()
            val (backward, _) = advanceAndCaptureMultiple(AdvanceDirection.Backward, times) { target, fraction -> exact[target] = fraction }
            assertTrue(motionBlursDrawn.get() > before)
            for (t in times) assertFramesEqual(seekSegment(step, exact.getValue(t)), backward.getValue(t), "backward at $t")
        }
    }

    // ── Between slides ──────────────────────────────────────────────────────────────────────────

    private fun crossing(blur: Double?, from: SlideSpec, to: SlideSpec, fraction: Float = 0.5f): Pair<RenderedFrame, Long> {
        lateinit var frame: RenderedFrame
        val before = motionBlursDrawn.get()
        withHarness(doc(blur, from, to)) { frame = seekSegment(crossFromStateIndex(0), fraction) }
        return frame to motionBlursDrawn.get() - before
    }

    @Test
    fun `an element that travels in a Magic Move is blurred, a resting one is not`() {
        val magic = TransitionSpec(type = TransitionType.MagicMove, durationMs = 200, curve = Curve.Linear)
        val still = box(id = "still", y = 180.0)
        val from = slide("s0", box(), still, transition = magic)
        val to = slide("s1", box(x = 220.0), still)
        val (sharp, _) = crossing(null, from, to)
        val (blurred, count) = crossing(1.0, from, to)
        assertTrue(count > 0)
        val moving = diffFrames(sharp, blurred, excludeBox = intArrayOf(20, 20, 300, 60))
        assertTrue(moving.differingPixels > 0)
        assertEquals(0, moving.differingPixelsOutsideBox, "only along the way of the moving box")
        assertEquals(0L, crossing(1.0, slide("s0", still, transition = magic), slide("s1", still)).second)
    }

    @Test
    fun `a pushed slide is blurred and the background does not show between the slides`() {
        val push = TransitionSpec(type = TransitionType.Push, direction = "rightToLeft", durationMs = 400, curve = Curve.Linear)
        fun plain(id: String, color: String, transition: TransitionSpec? = null) =
            slide(id, transition = transition).copy(background = Fill.Solid(color))
        val (sharp, _) = crossing(null, plain("s0", "#FF0000", push), plain("s1", "#00FF00"))
        val (blurred, count) = crossing(1.0, plain("s0", "#FF0000", push), plain("s1", "#00FF00"))
        assertTrue(count > 0)
        assertFramesEqual(sharp, blurred, "two plain slides")

        val withBox = slide("s0", box(x = 260.0), transition = push)
        val (sharpBox, _) = crossing(null, withBox, slide("s1"))
        val (blurredBox, _) = crossing(1.0, withBox, slide("s1"))
        assertNotEquals(0, diffFrames(sharpBox, blurredBox).differingPixels, "what is on the slide")
    }
}
