package dev.sebastiano.ciacola.timeline

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** Which arrow presses on a curve handle belong together, without a real clock. */
class CurveNudgeBurstTest {

    @Test
    fun `each press counts from the one before it`() {
        val burst = CurveNudgeBurst()
        val first = burst.keyFor("a", nowMs = 1_000)
        assertEquals(first, burst.keyFor("a", nowMs = 1_300))
        assertEquals(first, burst.keyFor("a", nowMs = 1_300 + NUDGE_BURST_GAP_MS))
        assertNotEquals(first, burst.keyFor("a", nowMs = 1_301 + 2 * NUDGE_BURST_GAP_MS), "a pause starts a new step")
    }

    @Test
    fun `another handle or another editor starts a new step`() {
        val burst = CurveNudgeBurst()
        val first = burst.keyFor("a", nowMs = 1_000)
        val other = burst.keyFor("b", nowMs = 1_001)
        assertNotEquals(first, other)
        assertNotEquals(first, burst.keyFor("a", nowMs = 1_002), "back on the first handle, but not the same burst")
        assertNotEquals(CurveNudgeBurst().keyFor("a", nowMs = 1_003), CurveNudgeBurst().keyFor("a", nowMs = 1_003))
    }

    @Test
    fun `gestures with one key are one undo step`() {
        val controller = TimelineFixtures.controller()
        val start = controller.store.document
        fun nudge(key: Any, title: String) {
            controller.beginGesture("Edit curve", mergeKey = key)
            controller.applyDocumentMutation("Edit curve", useActiveGesture = true) { it.copy(title = title) }
            controller.commitActiveGesture()
        }
        val key = Any()
        nudge(key, "one")
        nudge(key, "two")
        assertEquals(1, controller.store.undoHistoryLabels().size)
        nudge(Any(), "three")
        assertEquals(2, controller.store.undoHistoryLabels().size)
        controller.store.undo()
        controller.store.undo()
        assertEquals(start, controller.store.document)
    }
}
