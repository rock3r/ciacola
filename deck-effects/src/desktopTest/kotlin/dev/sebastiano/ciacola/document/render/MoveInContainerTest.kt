package dev.sebastiano.ciacola.document.render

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
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TablePayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.text.v2.MagicTextV2TestSupport
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * `moveIn` on an element in a container that is scaled or turned. On the slide it must move like the same
 * element without the container. The slide is 400 by 240, so an element moves 432 px across or 272 px down.
 */
class MoveInContainerTest {

    @BeforeTest
    fun loadSkia() = MagicTextV2TestSupport.ensureComposeRegistered()

    private fun doc(node: NodeSpec, blur: Double? = null) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "move-in-container",
        stage = compactStage(),
        defaultTheme = "t",
        themes = mapOf("t" to DeckThemeSpec(preset = "stageDark")),
        motionBlur = blur,
        slides = listOf(
            SlideSpec(id = "s0", background = Fill.Solid("#000000"), beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node)),
        ),
    )

    /** The step of [node] at each of [fractions]. */
    private fun framesOf(node: NodeSpec, vararg fractions: Float, reducedMotion: Boolean? = null, blur: Double? = null): List<RenderedFrame> =
        DocumentStageHarness(
            initialDocument = doc(node, blur),
            initialConfig = DocumentRenderConfig(baseDensity = 1f, fontsDir = bundledFontsDirPath(), reducedMotion = reducedMotion),
        ).use { stage -> fractions.map { stage.seekSegment(stage.valueStateIndex(0, 0), it) } }

    private fun enter(direction: String? = null, by: DeliveryBy = DeliveryBy.Whole, curve: Curve? = Curve.Linear) = Build.Enter(
        beat = 1, effect = "moveIn", direction = direction, by = by, stagger = Stagger(ms = 0), durationMs = 400, curve = curve,
    )

    private fun exit(direction: String? = null) =
        Build.Exit(beat = 1, effect = "moveIn", direction = direction, durationMs = 400, curve = Curve.Linear)

    private fun box(x: Double?, y: Double?, w: Double, h: Double, vararg builds: Build) = NodeSpec(
        id = "n",
        frame = FrameSpec(x, y, w, h),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#38BDF8")),
        builds = builds.toList(),
    )

    /** Its middle is the point (200, 120) of the slide, around which it turns and scales. */
    private fun group(child: NodeSpec, scale: Double = 1.0, rotation: Double = 0.0, vararg builds: Build) = NodeSpec(
        id = "g",
        frame = FrameSpec(100.0, 60.0, 200.0, 120.0),
        scale = ScaleValue.Uniform(scale),
        rotation = rotation,
        stack = ContainerPayload(children = listOf(child)),
        builds = builds.toList(),
    )

    // Each of these rests at 210..250 across and 100..120 down on the slide.
    private fun alone(vararg builds: Build) = box(210.0, 100.0, 40.0, 20.0, *builds)
    private fun inHalfSize(vararg builds: Build) = group(box(120.0, 20.0, 80.0, 40.0, *builds), scale = 0.5)
    private fun inDoubleSize(vararg builds: Build) = group(box(105.0, 50.0, 20.0, 10.0, *builds), scale = 2.0)
    private fun inQuarterTurn(vararg builds: Build) = group(box(80.0, 10.0, 20.0, 40.0, *builds), rotation = 90.0)
    private fun inPlainGroup(vararg builds: Build) = group(box(110.0, 40.0, 40.0, 20.0, *builds))

    private fun RenderedFrame.litPixels(): Int = countNonMatchingPixels(0, 0, 0)

    private fun RenderedFrame.isLit(x: Int, y: Int): Boolean = pixelRgba(x, y).let { it[1] > 60 }

    private fun assertMovesLike(expected: NodeSpec, actual: NodeSpec, vararg fractions: Float, what: String, tolerance: Int = 8, blur: Double? = null) {
        val frames = framesOf(expected, *fractions, blur = blur)
        assertTrue(frames.any { it.litPixels() > 0 }, "$what: the element shows at one of the moments")
        for ((i, frame) in framesOf(actual, *fractions, blur = blur).withIndex()) {
            assertFramesEqual(frames[i], frame, "$what at ${fractions[i]}", tolerance = tolerance)
        }
    }

    // ── Where it starts, and how far it goes ────────────────────────────────────────────────────

    @Test
    fun `a child of a smaller group starts outside of the slide`() {
        val (start, rest) = framesOf(inHalfSize(enter()), 0.02f, 1f)
        assertEquals(0, start.litPixels())
        assertTrue(rest.isLit(230, 110))
        assertMovesLike(alone(enter()), inHalfSize(enter()), 0.25f, 0.5f, 0.75f, what = "half the size")
    }

    @Test
    fun `a child of a zoomed group does not start far outside`() =
        // Half way, the box is at the left edge and shows in part.
        assertMovesLike(alone(enter()), inDoubleSize(enter()), 0.02f, 0.5f, 0.75f, what = "twice the size")

    @Test
    fun `a child with an offset starts outside of the slide too`() {
        // It rests at 310..510 across, so a part of it is past the right edge of the slide.
        val child = group(box(105.0, 50.0, 100.0, 10.0, enter()).copy(offset = Vec2(50.0, 0.0)), scale = 2.0)
        val (start, rest) = framesOf(child, 0.02f, 1f)
        assertEquals(0, start.litPixels())
        assertTrue(rest.isLit(350, 110))
        assertMovesLike(box(310.0, 100.0, 200.0, 20.0, enter()), child, 0.25f, 0.5f, 0.75f, what = "with an offset")
    }

    @Test
    fun `a child comes from the side of the slide that the author chose, and leaves to it`() {
        for (direction in listOf("left", "right", "up", "down")) {
            for (build in listOf<Build>(enter(direction), exit(direction))) {
                assertMovesLike(alone(build), inQuarterTurn(build), 0.25f, 0.5f, 0.75f, what = "a quarter turn, $build")
            }
        }
    }

    @Test
    fun `groups in groups count together`() {
        // The outer group doubles what the inner one halves, both around the same point.
        val inner = inHalfSize(enter()).copy(id = "inner", frame = FrameSpec(0.0, 0.0, 200.0, 120.0))
        val child = box(140.0, 40.0, 40.0, 20.0, enter())
        val nested = group(inner.copy(stack = ContainerPayload(children = listOf(child))), scale = 4.0)
        // The scale is 2 in all: 200 + (140 - 100) * 2 = 280.
        assertMovesLike(box(280.0, 80.0, 80.0, 40.0, enter()), nested, 0.25f, 0.5f, 0.75f, what = "nested groups")
    }

    @Test
    fun `an element that reaches over the edge at rest starts outside too`() {
        // It covers 100..500 of the slide, which is 400 wide.
        val large = group(box(50.0, 50.0, 200.0, 10.0, enter()), scale = 2.0)
        assertEquals(0, framesOf(large, 0.02f).single().litPixels())
        assertMovesLike(box(100.0, 100.0, 400.0, 20.0, enter()), large, 0.25f, 0.5f, 0.75f, what = "a large element")
    }

    // ── What must not change ────────────────────────────────────────────────────────────────────

    @Test
    fun `a plain group changes nothing`() {
        assertMovesLike(alone(enter()), inPlainGroup(enter()), 0.02f, 0.25f, 0.5f, 0.75f, what = "a plain group", tolerance = 0)
        // It rests at 350..450, but its way counts from its place in the group, as before: 432 px, not 482.
        val frame = framesOf(group(box(250.0, 40.0, 100.0, 20.0, enter())), 0.5f).single()
        assertEquals(listOf(false, true, true, false), listOf(132, 136, 232, 236).map { frame.isLit(it, 110) })
    }

    @Test
    fun `reduced motion still fades on the spot`() {
        val (expected, actual) = listOf(alone(enter()), inHalfSize(enter())).map { framesOf(it, 0.5f, reducedMotion = true).single() }
        assertTrue(actual.isLit(230, 110))
        assertFramesEqual(expected, actual, tolerance = 8)
    }

    // ── Pieces, layout and other effects ────────────────────────────────────────────────────────

    @Test
    fun `children that come in one by one move on the slide`() {
        val byChild = group(box(120.0, 20.0, 80.0, 40.0), scale = 0.5, rotation = 0.0, enter(by = DeliveryBy.Child))
        assertEquals(0, framesOf(byChild, 0.02f).single().litPixels())
        assertMovesLike(alone(enter()), byChild, 0.25f, 0.5f, 0.75f, what = "by child")
    }

    @Test
    fun `a child that is partly outside of its group starts outside of the slide too`() {
        // The group covers 0..400 of the slide, and the child covers 360..560.
        val byChild = group(box(180.0, 50.0, 100.0, 10.0), scale = 2.0, rotation = 0.0, enter(by = DeliveryBy.Child))
        val (start, late) = framesOf(byChild, 0.02f, 0.95f)
        assertEquals(0, start.litPixels())
        assertTrue(late.litPixels() > 0)
    }

    @Test
    fun `a child that a column places starts outside of the slide`() {
        val child = box(null, null, 80.0, 40.0, enter())
        val column = group(child, scale = 0.5).copy(stack = null, column = ContainerPayload(children = listOf(child)))
        // The content starts at the corner of the column, which is at (150, 90) on the slide.
        assertMovesLike(box(150.0, 90.0, 40.0, 20.0, enter()), column, 0.02f, 0.5f, 0.75f, what = "a column")
    }

    @Test
    fun `words and table rows start outside of the slide`() {
        val text = NodeSpec(
            id = "n",
            frame = FrameSpec(120.0, 20.0, 160.0, 60.0),
            text = TextPayload(value = RichTextValue.Plain("Go on"), size = 40.0, color = "#FFFFFF"),
            builds = listOf(enter(by = DeliveryBy.Word)),
        )
        val table = NodeSpec(
            id = "n",
            frame = FrameSpec(120.0, 20.0, 80.0, 40.0),
            table = TablePayload(rows = listOf(listOf(""), listOf("")), headerRows = 2, headerFill = "#38BDF8", lineColor = "#38BDF8"),
            builds = listOf(enter(by = DeliveryBy.Row)),
        )
        for ((what, node) in listOf("words" to text, "rows" to table)) {
            val (start, late) = framesOf(group(node, scale = 0.5), 0.05f, 0.9f)
            assertEquals(0, start.litPixels(), what)
            assertTrue(late.litPixels() > 0, what)
        }
    }

    @Test
    fun `a group that shrinks in the same step does not change the way of its child`() {
        val shrink = Build.Change(beat = 1, set = buildJsonObject { put("scale", 0.5) }, durationMs = 400, curve = Curve.Linear)
        val node = group(box(120.0, 20.0, 80.0, 40.0, enter()), scale = 1.0, rotation = 0.0, shrink)
        val (start, middle) = framesOf(node, 0.02f, 0.5f)
        assertEquals(0, start.litPixels())
        // The scale is 0.75, so the child would rest at 215..275. It is half of the 432 px away from there.
        assertEquals(listOf(true, true, false, false), listOf(2, 56, 62, 110).map { middle.isLit(it, 105) })
    }

    @Test
    fun `the motion blur follows the way on the slide`() {
        val sharp = framesOf(inHalfSize(enter()), 0.75f).single().litPixels()
        val blurred = framesOf(inHalfSize(enter()), 0.75f, blur = 1.0).single().litPixels()
        assertTrue(blurred > sharp, "the blur makes the element wider: $sharp to $blurred")
        // The group draws the blur at its own scale, so the soft ends differ a little.
        assertMovesLike(alone(enter()), inHalfSize(enter()), 0.75f, what = "with motion blur", tolerance = 30, blur = 1.0)
    }

    // ── The motion audit ────────────────────────────────────────────────────────────────────────

    @Test
    fun `the motion audit sees the same way as the slide shows`() {
        val inColumn = group(box(null, null, 20.0, 10.0, enter(curve = null)), scale = 2.0).let { it.copy(stack = null, column = it.stack) }
        val nodes = mapOf(
            "half the size" to inHalfSize(enter(curve = null)),
            "twice the size" to inDoubleSize(enter(curve = null)),
            "a quarter turn" to inQuarterTurn(enter(curve = null)),
            "a column" to inColumn,
        )
        for ((what, node) in nodes) assertEquals(emptyList(), auditDocumentMotion(doc(node)), what)
    }
}
