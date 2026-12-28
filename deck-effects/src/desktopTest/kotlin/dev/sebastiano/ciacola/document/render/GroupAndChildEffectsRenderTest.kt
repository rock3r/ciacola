package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Size
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.Affine2D
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.effects.v2.EffectBuildKind
import dev.sebastiano.ciacola.effects.v2.LayerState
import dev.sebastiano.ciacola.effects.v2.Perspective3D
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A container delivers its children one by one, and a child plays its own effect on the same step. Both
 * effects must show. Before, the effect of the child took the place of the one from its container.
 */
class GroupAndChildEffectsRenderTest {

    /** The container's build. Its third child plays from 200 to 800 ms. */
    private fun containerEnter(effect: String, args: Map<String, JsonElement> = emptyMap()) =
        Build.Enter(beat = 1, effect = effect, args = args, by = DeliveryBy.Child, stagger = Stagger(ms = 100), durationMs = 600, curve = Curve.Linear)

    private fun containerExit(effect: String) =
        Build.Exit(beat = 1, effect = effect, by = DeliveryBy.Child, stagger = Stagger(ms = 100), durationMs = 600, curve = Curve.Linear)

    private fun ownEmphasis(effect: String, after: String? = null) =
        Build.Emphasis(beat = 1, effect = effect, after = after, durationMs = 600, curve = Curve.Linear)

    private fun ownEnter(effect: String) = Build.Enter(beat = 1, effect = effect, durationMs = 600, curve = Curve.Linear)

    private fun box(id: String, x: Double, color: String, build: Build? = null) = NodeSpec(
        id = id,
        frame = FrameSpec(x, 0.0, 100.0, 100.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid(color)),
        builds = listOfNotNull(build),
    )

    private fun deck(vararg nodes: NodeSpec) = DeckDocument(
        id = "group-and-child",
        stage = compactStage(),
        defaultTheme = "t",
        themes = mapOf("t" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(id = "s", background = Fill.Solid("#000000"), beats = List(2) { BeatSpec() }, nodes = nodes.toList()),
        ),
    )

    /** Three boxes. The [container] build plays on each in turn, [own] only on the last one, the blue box. */
    private fun group(container: Build?, own: Build?) = deck(
        NodeSpec(
            id = "n",
            frame = FrameSpec(20.0, 50.0, 340.0, 100.0),
            stack = ContainerPayload(
                children = listOf(box("a", 0.0, "#FF0000"), box("b", 120.0, "#FF0000"), box("c", 240.0, "#0000FF", own)),
            ),
            builds = listOfNotNull(container),
        ),
    )

    private fun frameOf(
        document: DeckDocument,
        node: NodeSpec,
        timeMs: Float,
        inherited: ChildDeliveryOverride? = null,
        reducedMotion: Boolean = false,
    ): EvaluatedNodeFrame {
        val plan = SegmentPlanner.planSegment(document, "s", beat = 1, reducedMotion = reducedMotion)
        return DocumentMotionEvaluator.evaluateNode(
            rawNode = node,
            slide = document.slides.single(),
            clock = DeckClock(DocSegment.Beat("s", fromBeat = 0), t = timeMs, effMs = plan.segmentMs.toFloat()),
            segmentPlan = plan,
            stageSize = Size(400f, 240f),
            densityValue = 1f,
            colorResolver = DocumentColorResolver(themeSpec = document.themes["t"], baseTheme = resolveDeckTheme(document, "t")),
            reducedMotion = reducedMotion,
            inheritedDelivery = inherited,
        )
    }

    /** The blue box at [timeMs] into the step. */
    private fun blueBox(document: DeckDocument, timeMs: Float): EvaluatedNodeFrame {
        val container = document.slides.single().nodes.single()
        val delivered = frameOf(document, container, timeMs).childDeliveries["c"]
        return frameOf(document, container.children.single { it.id == "c" }, timeMs, delivered)
    }

    private fun layerAt(container: Build?, own: Build?, timeMs: Float): LayerState = blueBox(group(container, own), timeMs).layerState

    private fun lengthMs(document: DeckDocument) = SegmentPlanner.planSegment(document, "s", beat = 1).segmentMs.toFloat()

    /** The share of the blue box that shows, sparks around it included. */
    private fun RenderedFrame.blueShare(): Float {
        var count = 0
        for (y in 0 until height) for (x in BLUE_LEFT until width) if (pixelRgba(x, y)[2] > 127) count++
        return count / BOX_PIXELS
    }

    private fun sharesAt(document: DeckDocument, timesMs: List<Int>): List<Float> {
        val lengthMs = lengthMs(document)
        return DocumentStageHarness(document).use { h ->
            timesMs.map { h.seekSegment(h.valueStateIndex(0, 0), (it / lengthMs).coerceAtMost(1f)).blueShare() }
        }
    }

    // Content effects

    @Test
    fun `a child that shimmers after its container came in waits for its turn`() {
        val times = listOf(100, 350, 500, 650)
        val alone = sharesAt(group(containerEnter("sparkle"), own = null), times)
        val both = sharesAt(group(containerEnter("sparkle"), ownEmphasis("shimmer", after = "n")), times)
        assertEquals(0f, both.first(), "the turn of the box starts at 200 ms")
        assertTrue(alone[2] in 0.2f..0.9f, "the box is half in: $alone")
        for (i in times.indices) assertEquals(alone[i], both[i], 0.05f, "at ${times[i]} ms: $both, without the shimmer $alone")
    }

    @Test
    fun `a child that shimmers leaves with its container`() {
        val both = sharesAt(group(containerExit("sparkle"), ownEmphasis("shimmer")), listOf(100, 500, 700))
        assertTrue(both[0] > 0.9f, "its turn starts at 200 ms: $both")
        assertTrue(both[1] < 0.8f, "half out: $both")
        assertTrue(both[2] < 0.5f, "nearly out: $both")
    }

    @Test
    fun `a backward step shows both content effects too`() {
        val document = group(containerEnter("sparkle"), ownEmphasis("shimmer", after = "n"))
        val target = 400 / lengthMs(document)
        DocumentStageHarness(document, initialIndex = Storyboard.Index(0, 1)).use { h ->
            val (frames, _) = h.advanceAndCaptureMultiple(AdvanceDirection.Backward, listOf(target))
            val share = frames.getValue(target).blueShare()
            assertTrue(share in 0.02f..0.8f, "a third of the box is in: $share")
        }
    }

    @Test
    fun `the state of the child holds both content effects`() {
        val frame = blueBox(group(containerEnter("sparkle"), ownEmphasis("shimmer")), 350f)
        assertEquals("shimmer", frame.contentEffect?.effectId)
        assertEquals(350f / 600f, assertNotNull(frame.contentEffect).progress, 0.001f)
        assertEquals("sparkle", frame.containerContentEffect?.effectId)
        assertEquals(150f / 600f, assertNotNull(frame.containerContentEffect).progress, 0.001f)

        val single = blueBox(group(containerEnter("sparkle"), own = null), 350f)
        assertEquals("sparkle", single.contentEffect?.effectId)
        assertEquals(null, single.containerContentEffect)
    }

    // Layer effects

    @Test
    fun `a child that pulses while its container grows it from the bottom stays on the bottom`() {
        val grow = containerEnter("zoom", mapOf("axis" to JsonPrimitive("y"), "originY" to JsonPrimitive(1), "fade" to JsonPrimitive(false)))
        val pulse = ownEmphasis("pulse")
        for (timeMs in listOf(300f, 400f, 500f, 599f)) {
            val outer = layerAt(grow, null, timeMs)
            val inner = layerAt(null, pulse, timeMs)
            assertTrue(outer.scaleY < 0.95f, "still growing at $timeMs ms")
            // The pulse first, then the growth from the bottom edge.
            val growth = Affine2D(d = outer.scaleY.toDouble(), ty = BOX * (1 - outer.scaleY.toDouble()))
            val expected = layerCorners(BOX, BOX, inner, growth)
            val shown = layerCorners(BOX, BOX, layerAt(grow, pulse, timeMs), Affine2D.Identity)
            for (i in expected.indices) assertEquals(expected[i], shown[i], 0.05, "corner value $i at $timeMs ms")
        }
    }

    @Test
    fun `a child that pulses colour stays as dark as its container makes it`() {
        val dark = containerEnter("fromDarkness")
        val brightness = assertNotNull(layerAt(dark, null, 400f).colorMatrix)[0]
        assertTrue(brightness in 0.02f..0.5f, "still dark at 400 ms: $brightness")
        val tint = assertNotNull(layerAt(null, ownEmphasis("colorPulse"), 400f).colorMatrix)
        val both = assertNotNull(layerAt(dark, ownEmphasis("colorPulse"), 400f).colorMatrix)
        for (row in 0 until 3) for (column in 0 until 5) {
            assertEquals(tint[row * 5 + column] * brightness, both[row * 5 + column], 0.0001f, "row $row, column $column")
        }
        assertEquals(1f, both[18], 0.0001f, "the opacity stays")
    }

    @Test
    fun `a child that flips in keeps the turn of its container`() {
        val flip = containerEnter("flip")
        val outer = assertNotNull(layerAt(flip, null, 300f).perspective)
        val inner = assertNotNull(layerAt(null, ownEnter("flip"), 300f).perspective)
        val both = assertNotNull(layerAt(flip, ownEnter("flip"), 300f).perspective)
        // The right edge of the box, drawn by the child's turn and then by the container's one.
        val expected = outer.drawn(inner.drawn(50f to 20f))
        val shown = both.drawn(50f to 20f)
        assertEquals(expected.first, shown.first, 0.01f)
        assertEquals(expected.second, shown.second, 0.01f)
        assertTrue(shown.first < inner.drawn(50f to 20f).first - 0.5f, "narrower than with its own turn alone")

        val before = assertNotNull(layerAt(flip, ownEnter("flip"), 599f).perspective).drawn(50f to 20f)
        val after = assertNotNull(layerAt(flip, ownEnter("flip"), 601f).perspective).drawn(50f to 20f)
        assertTrue(abs(before.first - after.first) < 0.5f, "no jump when its own turn ends: $before, then $after")
    }

    private fun Perspective3D.drawn(point: Pair<Float, Float>): Pair<Float, Float> {
        val m = homography(0f, 0f)
        val (x, y) = point
        val depth = m[6] * x + m[7] * y + m[8]
        return (m[0] * x + m[1] * y + m[2]) / depth to (m[3] * x + m[4] * y + m[5]) / depth
    }

    @Test
    fun `a child that ripples keeps the ripple of its container`() {
        val liquid = containerEnter("liquid")
        val outer = assertNotNull(layerAt(liquid, null, 300f).distortion)
        val inner = assertNotNull(layerAt(null, ownEnter("liquid"), 300f).distortion)
        assertEquals(inner.copy(outer = outer), layerAt(liquid, ownEnter("liquid"), 300f).distortion)
    }

    // Reduced motion: all builds of a step start together

    @Test
    fun `with reduced motion an emphasis does not hide the fade of an enter`() {
        val shape = box("n", 0.0, "#0000FF").copy(builds = listOf(ownEnter("sparkle"), ownEmphasis("shimmer")))
        val content = assertNotNull(frameOf(deck(shape), shape, 75f, reducedMotion = true).contentEffect)
        assertEquals(EffectBuildKind.Enter, content.kind)
        assertEquals(0.5f, content.progress, 0.01f)

        val text = NodeSpec(
            id = "n",
            frame = FrameSpec(0.0, 0.0, 300.0, 80.0),
            text = TextPayload(value = RichTextValue.Plain("one two")),
            builds = listOf(ownEnter("keyboard"), ownEmphasis("auroraFill")),
        )
        val state = assertIs<DocumentTextRenderState.Build>(frameOf(deck(text), text, 75f, reducedMotion = true).textState)
        assertEquals(EffectBuildKind.Enter, state.kind)
        assertEquals("keyboard", state.effectId)
    }

    private companion object {
        const val BOX = 100.0
        const val BOX_PIXELS = 100f * 100f

        /** Between the second box, which ends at 240, and the blue one, which starts at 260. */
        const val BLUE_LEFT = 250
    }
}
