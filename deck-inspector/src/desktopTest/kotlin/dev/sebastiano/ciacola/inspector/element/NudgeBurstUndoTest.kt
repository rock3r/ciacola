package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Quick arrow-key nudges of the stage selection are one undo step. */
class NudgeBurstUndoTest {

    private fun controller(beat: Int = 0, allBuilds: Boolean = false): DocumentElementInspectorController {
        val store = DeckDocumentStore(arrangeTestDocument(), initialLoad = DeckLoadState.Loaded)
        return DocumentElementInspectorController(store).apply {
            selectLocation("s1", beat)
            selectNodes(setOf("b"))
            editAllBuilds = allBuilds
        }
    }

    private val DocumentElementInspectorController.steps: Int get() = store.undoHistoryLabels().size

    @Test
    fun `quick nudges are one undo step`() {
        for ((beat, allBuilds) in listOf(0 to false, 1 to false, 1 to true)) {
            val c = controller(beat, allBuilds)
            val start = c.store.document
            assertTrue(c.nudgeSelectedNodes(1.0, 0.0, nowMs = 1_000))
            assertTrue(c.nudgeSelectedNodes(1.0, 0.0, nowMs = 1_300))
            // Each press counts from the one before it, so a held key stays one burst.
            assertTrue(c.nudgeSelectedNodes(0.0, 10.0, nowMs = 1_300 + ELEMENT_NUDGE_BURST_GAP_MS))
            assertEquals(1, c.steps, "step $beat, all builds $allBuilds")
            c.store.undo()
            assertEquals(start, c.store.document)
            assertFalse(c.store.canUndo)
        }
    }

    @Test
    fun `a pause starts a new undo step`() {
        val c = controller()
        c.nudgeSelectedNodes(1.0, 0.0, nowMs = 1_000)
        c.nudgeSelectedNodes(1.0, 0.0, nowMs = 1_001 + ELEMENT_NUDGE_BURST_GAP_MS)
        assertEquals(2, c.steps)
    }

    @Test
    fun `another selection or build starts a new undo step`() {
        val c = controller()
        c.nudgeSelectedNodes(1.0, 0.0, nowMs = 1_000)
        c.selectNodes(setOf("a"))
        c.nudgeSelectedNodes(1.0, 0.0, nowMs = 1_100)
        c.selectNodes(setOf("b"))
        c.nudgeSelectedNodes(1.0, 0.0, nowMs = 1_200)
        assertEquals(3, c.steps, "back to the first element, but not the same burst")
        c.selectLocation("s1", 1)
        c.selectNodes(setOf("b"))
        c.nudgeSelectedNodes(1.0, 0.0, nowMs = 1_300)
        assertEquals(4, c.steps)
    }

    @Test
    fun `leaving the elements or the build and coming back starts a new undo step`() {
        val c = controller(beat = 1, allBuilds = false)
        val visits = listOf<Pair<String, () -> Unit>>(
            "nothing selected" to { c.selectNodes(emptySet()); c.selectNodes(setOf("b")) },
            "another build" to { c.selectLocation("s1", 0); c.selectLocation("s1", 1) },
            "the other builds switch" to { c.editAllBuilds = true },
        )
        c.nudgeSelectedNodes(1.0, 0.0, nowMs = 1_000)
        visits.forEachIndexed { index, (what, visit) ->
            visit()
            c.editAllBuilds = false
            c.nudgeSelectedNodes(1.0, 0.0, nowMs = 1_100L + index * 100)
            assertEquals(index + 2, c.steps, what)
        }
    }

    @Test
    fun `selecting the same elements again keeps the burst`() {
        val c = controller()
        c.nudgeSelectedNodes(1.0, 0.0, nowMs = 1_000)
        c.selectNodes(setOf("b"))
        c.selectLocation("s1", 0)
        c.nudgeSelectedNodes(1.0, 0.0, nowMs = 1_100)
        assertEquals(1, c.steps)
    }

    @Test
    fun `another edit or an undo starts a new undo step`() {
        val c = controller()
        c.nudgeSelectedNodes(1.0, 0.0, nowMs = 1_000)
        c.store.edit("Rename") { it.copy(title = "Renamed") }
        c.nudgeSelectedNodes(1.0, 0.0, nowMs = 1_100)
        assertEquals(3, c.steps)
        c.store.undo()
        val renamed = c.store.document
        c.nudgeSelectedNodes(5.0, 0.0, nowMs = 1_200)
        assertEquals(3, c.steps)
        c.store.undo()
        assertEquals(renamed, c.store.document, "the nudge after an undo is its own step")
    }
}
