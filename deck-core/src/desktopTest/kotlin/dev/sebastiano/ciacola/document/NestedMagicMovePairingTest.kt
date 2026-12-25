package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What the planner and the Studio's suggestions do with `match` keys inside a travelling container. */
class NestedMagicMovePairingTest {

    private fun box(id: String, match: String? = null) = NodeSpec(
        id = id,
        match = match,
        frame = FrameSpec(10.0, 10.0, 50.0, 50.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
    )

    private fun card(id: String, child: NodeSpec) = NodeSpec(
        id = id,
        match = "card",
        frame = FrameSpec(0.0, 0.0, 400.0, 300.0),
        stack = ContainerPayload(children = listOf(child)),
    )

    /** The fade out takes 2000 ms and the fade in 1500 ms, both longer than the 600 ms move. */
    private fun deck(from: NodeSpec, to: NodeSpec) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "nested-pairing",
        slides = listOf(
            SlideSpec(
                id = "a",
                nodes = listOf(card("card-a", from)),
                transition = TransitionSpec(
                    type = TransitionType.MagicMove,
                    durationMs = 600,
                    phases = Phases(exit = Timing(delayMs = 0, durationMs = 2000), enter = Timing(delayMs = 0, durationMs = 1500)),
                ),
            ),
            SlideSpec(id = "b", nodes = listOf(card("card-b", to))),
        ),
    )

    private fun segmentMs(from: NodeSpec, to: NodeSpec): Int = SegmentPlanner.planTransition(deck(from, to), "a", "b").segmentMs

    @Test
    fun `a transition does not wait for a fade when its keyed child moves`() {
        assertEquals(600, segmentMs(box("dot-a", "dot"), box("dot-b", "dot")))
    }

    @Test
    fun `a transition waits for the fades of children with one id and different keys`() {
        assertEquals(2000, segmentMs(box("dot", "one"), box("dot", "two")))
        assertEquals(2000, segmentMs(box("dot", "one"), box("dot")))
    }

    @Test
    fun `Pair with offers a child of the container that its own container pairs with`() {
        val doc = deck(box("dot-a"), box("dot-b"))
        val suggestions = NodeKeyEdits.matchSuggestions(doc, "b", "dot-b")
        assertEquals(listOf("dot-a"), suggestions.map { it.nodeId })
        val picked = NodeKeyEdits.pairWith(doc, "b", "dot-b", suggestions.single())
        assertTrue(NodeKeyEdits.matchSuggestions(picked, "b", "dot-b").isEmpty(), "the pair that it already has is not offered again")
    }
}
