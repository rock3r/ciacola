package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Moving an element inside a build moves it on every build unless the author picks `This build`,
 * and that choice never carries over to another selection, build or slide.
 */
class ApplyScopeDefaultTest {

    private fun controller(): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val store = DeckDocumentStore(arrangeTestDocument(), initialLoad = DeckLoadState.Loaded)
        return store to DocumentElementInspectorController(store = store, initialSlideId = "s1", initialBeat = 0)
    }

    private fun node(store: DeckDocumentStore, id: String): NodeSpec =
        store.document.slides.first().nodes.first { it.id == id }

    @Test
    fun allBuildsIsTheDefaultScope() {
        val (_, c) = controller()
        assertTrue(c.editAllBuilds)
        c.selectLocation("s1", 1)
        c.selectNode("b")
        assertTrue(c.editAllBuilds, "a selection inside a build starts on All builds")
    }

    @Test
    fun nudgeInsideABuildMovesTheBaseAndCreatesNoChange() {
        val (store, c) = controller()
        c.selectLocation("s1", 1)
        c.selectNode("b")
        assertTrue(c.nudgeSelectedNodes(1.0, 10.0))
        val b = node(store, "b")
        assertEquals(401.0, b.frame?.x)
        assertEquals(310.0, b.frame?.y)
        assertTrue(b.builds.none { it is Build.Change }, "no per-build change: ${b.builds}")
    }

    @Test
    fun stageDragInsideABuildMovesTheBaseAndCreatesNoChange() {
        val (store, c) = controller()
        c.selectLocation("s1", 1)
        c.selectNode("b")
        assertTrue(c.commitStageDrag("b", deltaX = 20.0, deltaY = 0.0))
        val b = node(store, "b")
        assertEquals(420.0, b.frame?.x)
        assertTrue(b.builds.none { it is Build.Change }, "no per-build change: ${b.builds}")
    }

    @Test
    fun thisBuildStaysTheExplicitPerBuildPath() {
        val (store, c) = controller()
        c.selectLocation("s1", 1)
        c.selectNode("b")
        c.editAllBuilds = false
        assertTrue(c.nudgeSelectedNodes(10.0, 0.0))
        val b = node(store, "b")
        assertEquals(400.0, b.frame?.x, "This build leaves the base alone")
        assertEquals(410.0, JsonMergePatch.resolveNodeAtBeat(b, 1).frame?.x)
        assertTrue(b.builds.any { it is Build.Change && it.beat == 1 })
        assertFalse(c.editAllBuilds, "the choice holds for more moves of the same selection")
    }

    @Test
    fun thisBuildDoesNotCarryOverToAnotherSelectionBuildOrSlide() {
        val (_, c) = controller()
        c.selectLocation("s1", 1)
        c.selectNode("b")

        c.editAllBuilds = false
        c.selectNode("c")
        assertTrue(c.editAllBuilds, "a new selection goes back to All builds")

        c.editAllBuilds = false
        c.selectNodes(setOf("b", "c"), primaryId = "b")
        assertTrue(c.editAllBuilds, "adding to the selection goes back to All builds")

        c.editAllBuilds = false
        c.activeBeat = 0
        assertTrue(c.editAllBuilds, "another build goes back to All builds")

        c.editAllBuilds = false
        c.activeSlideId = "other"
        assertTrue(c.editAllBuilds, "another slide goes back to All builds")

        c.editAllBuilds = false
        c.selectNodes(setOf("b", "c"), primaryId = "b")
        assertFalse(c.editAllBuilds, "selecting the same elements again keeps the choice")
    }
}
