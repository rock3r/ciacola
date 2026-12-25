package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Stagger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A start that the author gave by hand goes with the animation that it moves, in the same undo step. */
class DeletedAnimationStartTest {

    private val nodeIds = listOf("s1:prose", "s1:aside")

    /** Both elements enter and then pulse on step 1. Each enter has a start by hand. */
    private val deck = TimelineFixtures.deck().let { deck ->
        val builds = listOf(
            Build.Enter(beat = 1, effect = "dissolve", durationMs = 300),
            Build.Emphasis(beat = 1, effect = "pulse", durationMs = 200),
        )
        deck.copy(
            slides = deck.slides.map { slide ->
                if (slide.id != "s001") {
                    slide
                } else {
                    slide.copy(
                        beats = slide.beats.mapIndexed { step, beat ->
                            if (step == 1) beat.copy(stagger = Stagger(manual = mapOf("s1:prose" to 400, "s1:aside" to 250))) else beat
                        },
                        nodes = slide.nodes.map { if (it.id in nodeIds) it.copy(builds = builds) else it },
                    )
                }
            },
        )
    }

    private fun DocumentTimelineController.bars() = snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
        .filter { it.slideId == "s001" && it.beatIndex == 1 }

    /** Where the first animation of each element starts. */
    private fun DocumentTimelineController.starts() =
        nodeIds.map { id -> bars().single { it.nodeId == id && it.buildIndex == 0 }.trackPlan.startMs }

    private fun controller() = TimelineFixtures.controller(deck).apply {
        refreshSnapshot()
        updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
    }

    @Test
    fun `deleting the first animations of several elements drops their starts in one undo step`() {
        val controller = controller()
        assertEquals(listOf(400, 250), controller.starts())
        assertTrue(controller.selectAllTracks(controller.bars().filter { it.buildIndex == 0 }.map { it.trackId }))

        assertTrue(controller.deleteSelectedBuilds())

        assertEquals(listOf(0, 0), controller.starts())
        controller.performUndo()
        assertEquals(deck, controller.store.document)
    }

    @Test
    fun `reordering drops the start of that element only, in one undo step`() {
        val controller = controller()

        assertTrue(controller.moveBuild("s001", "s1:prose", fromIndex = 1, toIndex = 0))

        assertEquals(listOf(0, 250), controller.starts())
        controller.performUndo()
        assertEquals(deck, controller.store.document)
    }

    @Test
    fun `an element keeps its place after another one when its first animation goes or moves, in one undo step`() {
        val waiting = deck.copy(
            slides = deck.slides.map { slide ->
                if (slide.id != "s001") {
                    slide
                } else {
                    slide.copy(
                        beats = slide.beats.map { it.copy(stagger = null) },
                        nodes = slide.nodes.map { node ->
                            if (node.id != "s1:prose") node else node.copy(builds = listOf((node.builds[0] as Build.Enter).copy(after = "s1:aside"), node.builds[1]))
                        },
                    )
                }
            },
        )
        val edits = mapOf<String, DocumentTimelineController.() -> Boolean>(
            "delete" to { deleteBuild("s001", "s1:prose", 0) },
            "reorder" to { moveBuild("s001", "s1:prose", fromIndex = 1, toIndex = 0) },
        )
        for ((name, edit) in edits) {
            val controller = TimelineFixtures.controller(waiting).apply { refreshSnapshot() }
            assertEquals(listOf(500, 0), controller.starts(), "it starts when the other element has entered and pulsed")

            assertTrue(controller.edit())

            assertEquals(listOf(500, 0), controller.starts(), name)
            controller.performUndo()
            assertEquals(waiting, controller.store.document, name)
        }
    }
}
