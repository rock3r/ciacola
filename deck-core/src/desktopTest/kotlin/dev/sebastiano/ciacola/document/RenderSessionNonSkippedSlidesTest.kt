package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * [RenderSession.nonSkippedSlides] filters the slides once per document. A deck edit is a new
 * document, so the list must follow it at once.
 */
class RenderSessionNonSkippedSlidesTest {

    private fun deck(vararg slides: SlideSpec) = DeckDocument(id = "non-skipped", slides = slides.toList())

    @Test
    fun `the list is reused for the same document and follows every edit`() {
        val original = deck(SlideSpec(id = "a"), SlideSpec(id = "b", skipped = true), SlideSpec(id = "c"))
        var current = original
        val session = RenderSession.forPresent(documentProvider = { current })

        val first = session.nonSkippedSlides
        assertEquals(listOf("a", "c"), first.map { it.id })
        assertSame(first, session.nonSkippedSlides)

        // Un-skip "b": a new document, so a new list.
        current = deck(SlideSpec(id = "a"), SlideSpec(id = "b"), SlideSpec(id = "c"))
        assertEquals(listOf("a", "b", "c"), session.nonSkippedSlides.map { it.id })
        assertEquals(listOf("a", "b", "c"), session.nonSkippedSlidesOf(session.document).map { it.id })

        // Undo the edit.
        current = original
        assertEquals(listOf("a", "c"), session.nonSkippedSlides.map { it.id })
        assertEquals(DocSegment.Rest("a", 0), session.currentClock().segment)
    }
}
