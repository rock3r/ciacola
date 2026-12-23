package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.CrossSlideGeometry
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.Phases
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Timing
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Children of a matched container that exist on one slide only follow `fadeUnmatched`. */
class MagicMoveUnmatchedChildrenTest {

    private fun text(id: String) = NodeSpec(id = id, text = TextPayload(RichTextValue.Plain(id)))

    private fun deck(fadeUnmatched: Boolean): DeckDocument =
        deck(TransitionSpec(type = TransitionType.MagicMove, durationMs = 600, fadeUnmatched = fadeUnmatched))

    private fun deck(transition: TransitionSpec): DeckDocument {
        return DeckDocument(
            id = "unmatched-children",
            stage = compactStage(400, 240),
            slides = listOf(
                SlideSpec(
                    id = "a",
                    transition = transition,
                    nodes = listOf(NodeSpec(id = "box", frame = FrameSpec(20.0, 20.0, 200.0, 120.0), stack = ContainerPayload(children = listOf(text("shared"), text("only-a"))))),
                ),
                SlideSpec(
                    id = "b",
                    nodes = listOf(NodeSpec(id = "box", frame = FrameSpec(160.0, 100.0, 200.0, 120.0), stack = ContainerPayload(children = listOf(text("shared"), text("only-b"))))),
                ),
            ),
        )
    }

    /** `(exitAlpha, enterAlpha)` the matched box hands its one-sided children at [t]. */
    private fun alphasAt(doc: DeckDocument, t: Float): Pair<Float, Float> {
        val (a, b) = doc.slides
        val pair = CrossSlideGeometry.matchCrossSlidePairs(a, b, doc.stage).pairs.single { it.nodeId == "box" }
        val plan = SegmentPlanner.planTransition(doc, "a", "b")
        val eval = DocumentMotionEvaluator.evaluateTravellingNode(
            pair = pair,
            moveTrack = plan.tracks.first { it.nodeId == "box" && it.kind == TrackKind.TransitionMove },
            clock = DeckClock(t = t, effMs = plan.segmentMs.toFloat(), segment = DocSegment.Cross("a", "b")),
            transitionSpec = a.transition!!,
            colorResolver = DocumentColorResolver(themeSpec = null, baseTheme = resolveDeckTheme(doc), slidePaletteSpec = null),
            unmatchedCutInMs = SegmentPlanner.unmatchedCutInMs(plan.tracks, a.transition!!),
        )
        return eval.exitAlpha to eval.enterAlpha
    }

    @Test
    fun `without fadeUnmatched one-sided children cut like top-level objects`() {
        val doc = deck(fadeUnmatched = false)
        val plan = SegmentPlanner.planTransition(doc, "a", "b")
        // The one-sided children are not planner tracks: the travelling box draws them.
        assertTrue(plan.tracks.none { it.nodeId == "only-a" || it.nodeId == "only-b" }, "${plan.tracks}")
        val moveEnd = SegmentPlanner.unmatchedCutInMs(plan.tracks, doc.slides[0].transition!!)
        assertEquals(600, moveEnd)
        // Gone from the very first frame and absent throughout the move.
        for (t in listOf(0f, 1f, 150f, 300f, 599f)) {
            val (exit, enter) = alphasAt(doc, t)
            assertEquals(0f, exit, "exit at $t")
            assertEquals(0f, enter, "enter at $t")
        }
        // In once the move has finished.
        assertEquals(1f, alphasAt(doc, 600f).second)
    }

    @Test
    fun `with fadeUnmatched one-sided children still fade across the move`() {
        val (exit, enter) = alphasAt(deck(fadeUnmatched = true), 300f)
        assertTrue(exit in 0.01f..0.99f && enter in 0.01f..0.99f, "exit=$exit enter=$enter")
    }

    @Test
    fun `the transition waits for one-sided children that enter after the move`() {
        val doc = deck(TransitionSpec(type = TransitionType.MagicMove, durationMs = 600, phases = Phases(enter = Timing(delayMs = 300))))
        val plan = SegmentPlanner.planTransition(doc, "a", "b")
        assertEquals(900, plan.segmentMs)
        assertEquals(1f, alphasAt(doc, plan.segmentMs.toFloat()).second, "fully in when the transition ends")
    }

    @Test
    fun `one-sided children use the default duration, not the length of the whole transition`() {
        val phases = Phases(move = Timing(durationMs = 1000), exit = Timing(delayMs = 0), enter = Timing(delayMs = 0))
        val doc = deck(TransitionSpec(type = TransitionType.MagicMove, phases = phases))
        assertEquals(1000, SegmentPlanner.planTransition(doc, "a", "b").segmentMs)
        // A top-level object with the same phases takes the default 500 ms.
        assertEquals(0f to 1f, alphasAt(doc, 500f))
    }
}
