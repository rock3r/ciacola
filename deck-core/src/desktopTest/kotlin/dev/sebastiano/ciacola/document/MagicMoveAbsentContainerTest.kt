package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A Magic Move does not draw what is in a container that enters later on the next slide, or that has
 * already left the previous one. The plan must not give those objects tracks or wait for them.
 */
class MagicMoveAbsentContainerTest {

    private val move = TransitionSpec(type = TransitionType.MagicMove, durationMs = 600, curve = Curve.Linear)

    /** Its own motion ends 1500 ms into the transition, long after the 600 ms move. */
    private val late = UnmatchedMotion(delayMs = 900, durationMs = 600)

    private fun box(id: String, x: Double, y: Double = 100.0, motion: MagicMoveNodeMotion? = null) =
        NodeSpec(id = id, frame = FrameSpec(x, y, 100.0, 100.0), shape = ShapePayload(geometry = ShapeGeometry.Rect), magicMove = motion)

    private val child = box("child", 0.0, 0.0, MagicMoveNodeMotion(exit = late, enter = late))

    private fun container(kind: NodeKind, id: String, builds: List<Build>, vararg children: NodeSpec): NodeSpec {
        val payload = ContainerPayload(children = children.toList())
        return NodeSpec(
            id = id,
            frame = FrameSpec(100.0, 300.0, 400.0, 300.0),
            stack = payload.takeIf { kind == NodeKind.Stack },
            row = payload.takeIf { kind == NodeKind.Row },
            column = payload.takeIf { kind == NodeKind.Column },
            builds = builds,
        )
    }

    private fun stack(id: String, builds: List<Build>, vararg children: NodeSpec) = container(NodeKind.Stack, id, builds, *children)

    private fun entersOn(beat: Int) = listOf(Build.Enter(beat = beat, effect = "dissolve", durationMs = 300))

    private val exitsOnClick = listOf(Build.Exit(beat = 1, effect = "dissolve", durationMs = 300))

    private fun plan(from: List<NodeSpec>, to: List<NodeSpec>, transition: TransitionSpec = move) = SegmentPlanner.planTransition(
        DeckDocument(
            format = CURRENT_DECK_FORMAT_VERSION,
            id = "absent-container",
            slides = listOf(
                SlideSpec(id = "a", beats = listOf(BeatSpec(), BeatSpec()), transition = transition, nodes = from),
                SlideSpec(id = "b", beats = listOf(BeatSpec(), BeatSpec()), nodes = to),
            ),
        ),
        "a",
        "b",
    )

    /** Slides that share one moving box; [leaving] and [arriving] are on one of them only. */
    private fun planWithMove(leaving: List<NodeSpec> = emptyList(), arriving: List<NodeSpec> = emptyList(), transition: TransitionSpec = move) =
        plan(listOf(box("shared", 100.0)) + leaving, listOf(box("shared", 900.0)) + arriving, transition)

    private fun assertOnlyTheMove(planned: SegmentPlan, label: String) {
        assertEquals(listOf("shared" to TrackKind.TransitionMove), planned.tracks.map { it.nodeId to it.kind }, label)
        assertEquals(600, planned.segmentMs, "$label: the transition ends with the move")
    }

    @Test
    fun `an object in a container that enters later has no track`() {
        for (kind in listOf(NodeKind.Stack, NodeKind.Row, NodeKind.Column)) {
            for (beat in 0..1) {
                assertOnlyTheMove(planWithMove(arriving = listOf(container(kind, "group", entersOn(beat), child))), "$kind on beat $beat")
            }
        }
    }

    @Test
    fun `an object in a container that has left has no track`() {
        for (kind in listOf(NodeKind.Stack, NodeKind.Row, NodeKind.Column)) {
            assertOnlyTheMove(planWithMove(leaving = listOf(container(kind, "group", exitsOnClick, child))), "$kind")
        }
    }

    @Test
    fun `an absent container hides objects two levels down`() {
        val inner = stack("inner", emptyList(), child)
        assertOnlyTheMove(planWithMove(arriving = listOf(stack("outer", entersOn(1), inner))), "arriving")
        assertOnlyTheMove(planWithMove(leaving = listOf(stack("outer", exitsOnClick, inner))), "leaving")
    }

    @Test
    fun `an absent container inside a present one hides its objects only`() {
        val arriving = planWithMove(arriving = listOf(stack("outer", emptyList(), stack("inner", entersOn(1), child), box("shown", 200.0))))
        assertEquals(listOf("outer", "shown"), arriving.tracks.filter { it.kind == TrackKind.TransitionEnter }.map { it.nodeId })
        val leaving = planWithMove(leaving = listOf(stack("outer", emptyList(), stack("inner", exitsOnClick, child), box("shown", 200.0))))
        assertEquals(listOf("outer", "shown"), leaving.tracks.filter { it.kind == TrackKind.TransitionExit }.map { it.nodeId })
    }

    @Test
    fun `an object in an absent container takes no place in the stagger order`() {
        val staggered = move.copy(stagger = Stagger(ms = 100))
        val after = box("after", 700.0, 300.0)
        val arriving = planWithMove(arriving = listOf(stack("group", entersOn(1), child), after), transition = staggered)
        assertEquals(0, arriving.tracks.single { it.nodeId == "after" }.startMs, "arriving")
        val leaving = planWithMove(leaving = listOf(stack("group", exitsOnClick, child), after), transition = staggered)
        assertEquals(0, leaving.tracks.single { it.nodeId == "after" }.startMs, "leaving")
    }

    @Test
    fun `a transition with nothing to draw keeps its own duration`() {
        val planned = plan(emptyList(), listOf(stack("group", entersOn(1), child)))
        assertEquals(listOf(TrackKind.TransitionSlide), planned.tracks.map { it.kind })
        assertEquals(600, planned.segmentMs)
    }

    @Test
    fun `an object does not move into a container that enters later`() {
        val planned = planWithMove(leaving = listOf(box("child", 500.0)), arriving = listOf(stack("group", entersOn(1), child)))
        assertEquals(
            listOf(TrackKind.TransitionExit),
            planned.tracks.filter { it.nodeId == "child" }.map { it.kind },
            "the object on the first slide leaves, and nothing arrives for it",
        )
        assertEquals(600, planned.segmentMs)
    }

    /** Guard: this must not change. */
    @Test
    fun `an object in a container that is on the slide keeps its container's track`() {
        val arriving = planWithMove(arriving = listOf(stack("group", exitsOnClick, child)))
        val enter = arriving.tracks.single { it.nodeId == "group" && it.kind == TrackKind.TransitionEnter }
        assertEquals(enter.copy(nodeId = "child"), arriving.tracks.single { it.nodeId == "child" })

        // It entered on a click, so it is on the slide when the transition starts.
        val leaving = planWithMove(leaving = listOf(stack("group", entersOn(1), child)))
        val exit = leaving.tracks.single { it.nodeId == "group" && it.kind == TrackKind.TransitionExit }
        assertEquals(exit.copy(nodeId = "child"), leaving.tracks.single { it.nodeId == "child" })
    }

    /** Guard: the builds of a loupe drive its lens, and what is under it stays on the slide. */
    @Test
    fun `an object under a loupe whose lens enters later keeps its track`() {
        val loupe = NodeSpec(
            id = "lens",
            frame = FrameSpec(100.0, 300.0, 400.0, 300.0),
            loupe = LoupePayload(target = "under", children = listOf(box("under", 0.0, 0.0))),
            builds = entersOn(1),
        )
        val planned = planWithMove(arriving = listOf(loupe))
        assertTrue(planned.tracks.any { it.nodeId == "under" && it.kind == TrackKind.TransitionEnter }, "${planned.tracks}")
    }
}
