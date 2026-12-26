package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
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
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.effects.v2.EffectClip
import dev.sebastiano.ciacola.effects.v2.EffectDirection8
import dev.sebastiano.ciacola.effects.v2.LayerState
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A child that a container brings in with a clip, and that brings itself in with a clip on the same
 * step, shows only what both clips show. Before, the child's own clip replaced the container's one, so
 * the child jumped to nearly whole and then shrank when its own animation ended.
 */
class CombinedClipRenderTest {

    /** An effect with its direction. */
    private data class Clipping(val effect: String, val direction: String? = null)

    private val wipeRight = Clipping("wipe", "leftToRight")
    private val pairs = listOf(
        wipeRight to wipeRight,
        wipeRight to Clipping("wipe", "topToBottom"),
        wipeRight to Clipping("wipe", "rightToLeft"),
        wipeRight to Clipping("iris", "in"),
        Clipping("iris", "out") to wipeRight,
        Clipping("iris", "in") to Clipping("iris", "in"),
        Clipping("iris", "in") to Clipping("iris", "out"),
    )

    private fun Clipping.build(exit: Boolean, by: DeliveryBy): Build {
        // The container's third child starts 200 ms after the first one.
        val stagger = Stagger(ms = 100).takeIf { by == DeliveryBy.Child }
        return if (exit) {
            Build.Exit(beat = 1, effect = effect, direction = direction, by = by, stagger = stagger, durationMs = 600, curve = Curve.Linear)
        } else {
            Build.Enter(beat = 1, effect = effect, direction = direction, by = by, stagger = stagger, durationMs = 600, curve = Curve.Linear)
        }
    }

    private fun box(id: String, x: Double, color: String, build: Build? = null) = NodeSpec(
        id = id,
        frame = FrameSpec(x, 0.0, 100.0, 100.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid(color)),
        builds = listOfNotNull(build),
    )

    /** Three boxes. The container's build plays on each box in turn, [own] only on the last one, the blue box. */
    private fun deck(container: Clipping?, own: Clipping?, exit: Boolean = false) = DeckDocument(
        id = "two-clips",
        stage = compactStage(),
        defaultTheme = "t",
        themes = mapOf("t" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s",
                background = Fill.Solid("#000000"),
                beats = List(2) { BeatSpec() },
                nodes = listOf(
                    NodeSpec(
                        id = "n",
                        frame = FrameSpec(20.0, 50.0, 340.0, 100.0),
                        stack = ContainerPayload(
                            children = listOf(
                                box("a", 0.0, "#FF0000"),
                                box("b", 120.0, "#FF0000"),
                                box("c", 240.0, "#0000FF", own?.build(exit, DeliveryBy.Whole)),
                            ),
                        ),
                        builds = listOfNotNull(container?.build(exit, DeliveryBy.Child)),
                    ),
                ),
            ),
        ),
    )

    private fun lengthMs(document: DeckDocument) = SegmentPlanner.planSegment(document, "s", beat = 1).segmentMs.toFloat()

    /** The layer of the blue box at [timeMs] into the step. */
    private fun layerAt(document: DeckDocument, timeMs: Float): LayerState {
        val slide = document.slides.single()
        val container = slide.nodes.single()
        val plan = SegmentPlanner.planSegment(document, "s", beat = 1)
        fun evaluate(node: NodeSpec, inherited: ChildDeliveryOverride?) = DocumentMotionEvaluator.evaluateNode(
            rawNode = node,
            slide = slide,
            clock = DeckClock(DocSegment.Beat("s", fromBeat = 0), t = timeMs, effMs = plan.segmentMs.toFloat()),
            segmentPlan = plan,
            stageSize = Size(400f, 240f),
            densityValue = 1f,
            colorResolver = DocumentColorResolver(themeSpec = document.themes["t"], baseTheme = resolveDeckTheme(document, "t")),
            reducedMotion = false,
            inheritedDelivery = inherited,
        )
        val delivered = evaluate(container, null).childDeliveries["c"]
        return evaluate(container.children.single { it.id == "c" }, delivered).layerState
    }

    /** The part of the box that wipes in one direction leave: the smallest one. */
    private fun LayerState.shownPart(): Float =
        if (alpha <= 0f) 0f else clip.shapes.minOfOrNull { assertIs<EffectClip.Wipe>(it).revealFraction } ?: 1f

    @Test
    fun `the state of the child holds the clip of the container and its own`() {
        val document = deck(wipeRight, wipeRight)
        // The container's wipe of this child plays from 200 to 800 ms, the child's own one from 0 to 600 ms.
        val expected = mapOf(199f to 0f, 201f to 1f / 600f, 400f to 200f / 600f, 599f to 399f / 600f, 601f to 401f / 600f, 800f to 1f)
        for ((timeMs, part) in expected) {
            assertEquals(part, layerAt(document, timeMs).shownPart(), 0.001f, "at $timeMs ms")
        }
        assertEquals(2, layerAt(document, 400f).clip.shapes.size)
    }

    @Test
    fun `an exit keeps both clips too`() {
        val document = deck(wipeRight, wipeRight, exit = true)
        val expected = mapOf(100f to 500f / 600f, 199f to 401f / 600f, 201f to 399f / 600f, 400f to 200f / 600f, 599f to 1f / 600f, 601f to 0f)
        for ((timeMs, part) in expected) {
            assertEquals(part, layerAt(document, timeMs).shownPart(), 0.001f, "at $timeMs ms")
        }
    }

    @Test
    fun `an element with one clip has the same state as before`() {
        val half = LayerState(alpha = 1f, clip = EffectClip.Wipe(EffectDirection8.LeftToRight, revealFraction = 0.5f, isExit = false))
        assertEquals(half, layerAt(deck(container = null, own = wipeRight), 300f), "its own clip")
        assertEquals(half, layerAt(deck(container = wipeRight, own = null), 500f), "the clip of its container")

        val fade = LayerState(alpha = 0.5f)
        assertSame(half.clip, DocumentMotionEvaluator.combineLayerStates(half, fade).clip, "no new clip next to a fade")
        assertSame(half.clip, DocumentMotionEvaluator.combineLayerStates(fade, half).clip, "no new clip next to a fade")
    }

    @Test
    fun `a mask at the resting place combines with other clips`() {
        val wipe = EffectClip.Wipe(EffectDirection8.LeftToRight, revealFraction = 0.5f)
        val iris = EffectClip.Iris(Offset(0.5f, 0.5f), radiusFraction = 0.5f)
        val wide = EffectClip.RestBounds(20f, 2f, 20f, 2f)
        val tall = EffectClip.RestBounds(1f, 30f, 1f, 30f)
        assertEquals(EffectClip.RestBounds(1f, 2f, 1f, 2f), wide and tall)
        assertEquals(EffectClip.Combined(wide, listOf(wipe)), wide and wipe)
        assertEquals(EffectClip.Combined(wide, listOf(wipe)), wipe and wide)
        assertEquals(EffectClip.Combined(EffectClip.RestBounds(1f, 2f, 1f, 2f), listOf(wipe, iris)), (wide and wipe) and (tall and iris))
    }

    private fun RenderedFrame.bluePixels(): Set<Int> {
        val out = HashSet<Int>()
        for (y in 0 until height) for (x in 0 until width) if (pixelRgba(x, y)[2] > 127) out += y * width + x
        return out
    }

    /** The visible pixels of the blue box at each of [timesMs] into the step. */
    private fun shownAt(document: DeckDocument, timesMs: List<Int>): List<Set<Int>> {
        val lengthMs = lengthMs(document)
        return DocumentStageHarness(document).use { h ->
            timesMs.map { h.seekSegment(h.valueStateIndex(0, 0), (it / lengthMs).coerceAtMost(1f)).bluePixels() }
        }
    }

    @Test
    fun `the visible part never shrinks while the child comes in`() {
        val times = listOf(100, 199, 201, 300, 400, 500, 599, 601, 700, 790)
        for ((container, own) in pairs) {
            val counts = shownAt(deck(container, own), times).map { it.size }
            for (i in 1 until counts.size) {
                assertTrue(counts[i] >= counts[i - 1], "$container, then $own: ${times[i - 1]} to ${times[i]} ms in $counts")
            }
            assertTrue(counts.last() > BOX_PIXELS * 9 / 10, "$container, then $own: nearly whole at the end of $counts")
        }
    }

    @Test
    fun `the visible part never grows while the child goes out`() {
        val times = listOf(10, 100, 199, 201, 300, 400, 500, 599, 601)
        for ((container, own) in pairs) {
            val counts = shownAt(deck(container, own, exit = true), times).map { it.size }
            for (i in 1 until counts.size) {
                assertTrue(counts[i] <= counts[i - 1], "$container, then $own: ${times[i - 1]} to ${times[i]} ms in $counts")
            }
            assertTrue(counts.first() > BOX_PIXELS * 9 / 10, "$container, then $own: nearly whole at the start of $counts")
        }
    }

    @Test
    fun `the child shows what each of the two clips shows alone`() {
        for (exit in listOf(false, true)) for ((container, own) in pairs) {
            val times = listOf(300, 400, 500)
            val both = shownAt(deck(container, own, exit), times)
            val byContainer = shownAt(deck(container, null, exit), times)
            val byItself = shownAt(deck(null, own, exit), times)
            for (i in times.indices) {
                val expected = byContainer[i] intersect byItself[i]
                // Pixels on the edge of both clips are darker than on the edge of one.
                val wrong = (expected - both[i]).size + (both[i] - expected).size
                assertTrue(wrong <= EDGE_PIXELS, "$container with $own, exit $exit, at ${times[i]} ms: $wrong pixels differ")
            }
        }
    }

    @Test
    fun `a backward step takes the same way back`() {
        val document = deck(wipeRight, wipeRight)
        val lengthMs = lengthMs(document)
        val targets = listOf(400, 580, 700).map { it / lengthMs }
        DocumentStageHarness(document, initialIndex = Storyboard.Index(0, 1)).use { h ->
            val shownFractions = HashMap<Float, Float>()
            val (frames, _) = h.advanceAndCaptureMultiple(
                AdvanceDirection.Backward, targets, onCapture = { target, fraction -> shownFractions[target] = fraction },
            )
            for (target in targets) {
                val timeMs = shownFractions.getValue(target) * lengthMs
                val expected = minOf((timeMs - 200f) / 600f, timeMs / 600f).coerceIn(0f, 1f)
                val shown = frames.getValue(target).bluePixels().size / BOX_PIXELS.toFloat()
                assertTrue(abs(shown - expected) <= 0.03f, "backward at $timeMs ms: $shown of the box, expected $expected")
            }
        }
    }

    private companion object {
        const val BOX_PIXELS = 100 * 100

        /** About one row of pixels along the edges of both clips. */
        const val EDGE_PIXELS = 300
    }
}
