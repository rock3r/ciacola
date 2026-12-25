package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ReorderedAnimationLoopTest {

    @Test
    fun `moving an animation above one that it waits for saves no loop and is one undo step`() {
        fun pulse(id: String, after: String? = null) = Build.Emphasis(beat = 1, id = id, effect = "pulse", after = after, durationMs = 300)
        val builds = mapOf(
            "s1:prose" to listOf(pulse("p1"), pulse("p2", after = "s1:aside")),
            "s1:aside" to listOf(pulse("a1", after = "s1:prose#p1")),
        )
        val deck = TimelineFixtures.deck().let { deck ->
            deck.copy(slides = deck.slides.map { slide ->
                slide.copy(nodes = slide.nodes.map { node -> builds[node.id]?.let { node.copy(builds = it) } ?: node })
            })
        }
        val controller = TimelineFixtures.controller(deck).apply { refreshSnapshot() }
        fun issues() = DeckDocumentCodec.validate(controller.store.document).map { it.code }.filter { it.startsWith("AFTER") }
        assertEquals(emptyList(), issues())

        assertTrue(controller.moveBuild("s001", "s1:prose", fromIndex = 1, toIndex = 0))

        val prose = controller.store.document.slides.first().nodes.first { it.id == "s1:prose" }
        assertEquals(listOf<String?>("p2", "p1"), prose.builds.map { it.id })
        assertEquals(emptyList(), issues())
        controller.performUndo()
        assertEquals(deck, controller.store.document)
    }
}
