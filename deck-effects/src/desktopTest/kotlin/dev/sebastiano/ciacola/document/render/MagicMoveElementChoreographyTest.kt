package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.document.CrossSlideGeometry
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MagicMoveElementSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlan
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Per element Magic Move delay, duration, curve and path (`stagger.manual` and `transition.elements`).
 * Path sampling uses Skia, so each test runs where Compose graphics are registered.
 */
@OptIn(ExperimentalTestApi::class)
class MagicMoveElementChoreographyTest {

    private fun box(id: String, x: Double, y: Double) =
        NodeSpec(id = id, frame = FrameSpec(x, y, 80.0, 40.0), text = TextPayload(RichTextValue.Plain(id)))

    private fun deck(transition: TransitionSpec) = DeckDocument(
        id = "choreography",
        stage = compactStage(800, 450),
        slides = listOf(
            SlideSpec(id = "a", transition = transition, nodes = listOf(box("one", 0.0, 200.0), box("two", 0.0, 300.0), box("three", 0.0, 400.0))),
            SlideSpec(id = "b", nodes = listOf(box("one", 400.0, 200.0), box("two", 400.0, 300.0), box("three", 400.0, 400.0))),
        ),
    )

    private val base = TransitionSpec(type = TransitionType.MagicMove, durationMs = 600, curve = Curve.Linear)

    private fun moveTrack(plan: SegmentPlan, id: String) = plan.tracks.single { it.nodeId == id && it.kind == TrackKind.TransitionMove }

    /** The element's drawn stage position (straight move plus path bend) at transition time [t]. */
    private fun positionAt(doc: DeckDocument, id: String, t: Float): Offset {
        val (a, b) = doc.slides
        val plan = SegmentPlanner.planTransition(doc, "a", "b")
        val pair = CrossSlideGeometry.matchCrossSlidePairs(a, b, doc.stage).pairs.single { it.nodeId == id }
        val eval = DocumentMotionEvaluator.evaluateTravellingNode(
            pair = pair,
            moveTrack = moveTrack(plan, id),
            clock = DeckClock(t = t, effMs = plan.segmentMs.toFloat(), segment = DocSegment.Cross("a", "b")),
            transitionSpec = a.transition!!,
            colorResolver = DocumentColorResolver(themeSpec = null, baseTheme = resolveDeckTheme(doc), slidePaletteSpec = null),
        )
        return Offset(eval.transform.tx.toFloat() + eval.pathOffset.x, eval.transform.ty.toFloat() + eval.pathOffset.y)
    }

    private fun withGraphics(block: () -> Unit) = runComposeUiTest { block() }

    private fun assertNear(expected: Offset, actual: Offset, message: String) {
        assertTrue(abs(expected.x - actual.x) < 0.75f && abs(expected.y - actual.y) < 0.75f, "$message: expected $expected, got $actual")
    }

    @Test
    fun `without overrides every element shares the move phase`() = withGraphics {
        val plan = SegmentPlanner.planTransition(deck(base), "a", "b")
        for (id in listOf("one", "two", "three")) {
            val track = moveTrack(plan, id)
            assertEquals(0 to 600, track.startMs to track.endMs, id)
            assertEquals(Curve.Linear, track.curve, id)
        }
        assertEquals(600, plan.segmentMs)
    }

    @Test
    fun `a manual stagger delays only that element`() = withGraphics {
        val doc = deck(base.copy(stagger = Stagger(manual = mapOf("two" to 300))))
        val plan = SegmentPlanner.planTransition(doc, "a", "b")
        assertEquals(300 to 900, moveTrack(plan, "two").let { it.startMs to it.endMs })
        assertEquals(0 to 600, moveTrack(plan, "one").let { it.startMs to it.endMs })
        assertNear(Offset(0f, 300f), positionAt(doc, "two", 299f), "two waits for its delay")
        assertNear(Offset(200f, 300f), positionAt(doc, "two", 600f), "two is halfway 300 ms after its start")
    }

    @Test
    fun `a duration longer than the base stretches the element and the transition`() = withGraphics {
        val doc = deck(base.copy(elements = mapOf("three" to MagicMoveElementSpec(durationMs = 1200))))
        val plan = SegmentPlanner.planTransition(doc, "a", "b")
        assertEquals(0 to 1200, moveTrack(plan, "three").let { it.startMs to it.endMs })
        assertEquals(0 to 600, moveTrack(plan, "one").let { it.startMs to it.endMs })
        assertEquals(1200, plan.segmentMs, "The transition lasts until the slowest element lands")
        assertEquals(1200, SegmentPlanner.unmatchedCutInMs(plan.tracks, doc.slides[0].transition!!))
        assertNear(Offset(100f, 400f), positionAt(doc, "three", 300f), "a quarter of the way at 300 ms")
        assertNear(Offset(400f, 200f), positionAt(doc, "one", 600f), "one has already landed")
    }

    @Test
    fun `an element curve replaces the shared curve`() = withGraphics {
        val doc = deck(base.copy(elements = mapOf("one" to MagicMoveElementSpec(curve = Curve.EaseIn))))
        val plan = SegmentPlanner.planTransition(doc, "a", "b")
        assertEquals(Curve.EaseIn, moveTrack(plan, "one").curve)
        assertEquals(600, moveTrack(plan, "one").endMs, "A curve alone keeps the shared duration")
        val eased = positionAt(doc, "one", 300f)
        assertTrue(eased.x < 150f, "ease-in lags at the midpoint: $eased")
        assertNear(Offset(200f, 300f), positionAt(doc, "two", 300f), "two stays linear")
    }

    @Test
    fun `a path bends the move and lands exactly`() = withGraphics {
        // A symmetric arch 150 units high at its middle.
        val path = "M 0 0 C 0 -200 400 -200 400 0"
        val doc = deck(base.copy(elements = mapOf("one" to MagicMoveElementSpec(path = path))))
        assertNear(Offset(0f, 200f), positionAt(doc, "one", 0f), "start")
        assertNear(Offset(200f, 50f), positionAt(doc, "one", 300f), "path midpoint")
        assertNear(Offset(400f, 200f), positionAt(doc, "one", 600f), "end")
        assertNear(Offset(200f, 300f), positionAt(doc, "two", 300f), "two keeps the straight line")
    }

    @Test
    fun `a path that ends off the destination still lands on it`() = withGraphics {
        val doc = deck(base.copy(elements = mapOf("one" to MagicMoveElementSpec(path = "M 0 0 L 100 0"))))
        assertNear(Offset(400f, 200f), positionAt(doc, "one", 600f), "lands on slide b's position")
        assertNear(Offset(200f, 200f), positionAt(doc, "one", 300f), "the mismatch spreads over the move")
    }

    @Test
    fun `an invalid path falls back to a straight move without throwing`() = withGraphics {
        for (bad in listOf("not a path", "M 0 0 C 1", "M NaN 0 L 1 1", "Q", "M 0 0 L 1e40 1e40")) {
            val doc = deck(base.copy(elements = mapOf("one" to MagicMoveElementSpec(path = bad))))
            assertNear(Offset(0f, 200f), positionAt(doc, "one", 0f), "start for '$bad'")
            assertNear(Offset(400f, 200f), positionAt(doc, "one", 600f), "end for '$bad'")
            val mid = positionAt(doc, "one", 300f)
            assertTrue(mid.x.isFinite() && mid.y.isFinite(), "finite midpoint for '$bad': $mid")
        }
        for (bad in listOf("not a path", "M 0 0 C 1", "Q")) {
            val doc = deck(base.copy(elements = mapOf("one" to MagicMoveElementSpec(path = bad))))
            assertNear(Offset(200f, 200f), positionAt(doc, "one", 300f), "unparsable '$bad' moves straight")
        }
        assertEquals(Offset.Zero, magicMovePathOffset("M 0 0 L 10 10", Float.NaN))
    }

    @Test
    fun `stepping forward then backward gives the same frames`() = withGraphics {
        val doc = deck(
            base.copy(
                stagger = Stagger(manual = mapOf("two" to 200)),
                elements = mapOf(
                    "one" to MagicMoveElementSpec(path = "M 0 0 C 0 -200 400 -200 400 0"),
                    "three" to MagicMoveElementSpec(durationMs = 900, curve = Curve.EaseOut),
                ),
            ),
        )
        val times = listOf(0f, 100f, 250f, 400f, 650f, 800f, 900f)
        val ids = listOf("one", "two", "three")
        val forward = times.map { t -> ids.map { positionAt(doc, it, t) } }
        val backward = times.reversed().map { t -> ids.map { positionAt(doc, it, t) } }.reversed()
        assertEquals(forward, backward)
        assertEquals(listOf(Offset(0f, 200f), Offset(0f, 300f), Offset(0f, 400f)), forward.first())
        for ((i, p) in forward.last().withIndex()) assertNear(Offset(400f, 200f + 100f * i), p, "landed ${ids[i]}")
    }
}
