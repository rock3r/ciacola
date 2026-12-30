package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.SlideSpec
import kotlin.test.Test
import kotlin.test.assertEquals

/** The App Bar breadcrumb for a deck and its position on stage. */
class StudioBreadcrumbTest {
    @Test
    fun `the breadcrumb shows no build step on a return slide, which has one on stage`() {
        val steps = listOf(BeatSpec(), BeatSpec())
        val doc = DeckDocument(
            id = "return",
            slides = listOf(
                SlideSpec(id = "hub", title = "Agenda", beats = steps),
                SlideSpec(id = "return", title = "Agenda again", reprise = "hub", beats = steps),
            ),
        )
        assertEquals(
            listOf("Slide 1 of 2 · \u201CAgenda\u201D · Build Step 1 of 2", "Slide 2 of 2 · \u201CAgenda again\u201D"),
            listOf(0, 1).map { formatStudioBreadcrumb(doc, it, 0, DeckSpecimenRegistry.Empty) },
        )
    }
}
