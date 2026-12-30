package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.visual.critique.VisualCritiqueCheckIds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * A visual critique can take minutes. Its findings get the places that their slides have when it ends.
 * A finding also goes when a slide next to it changes, so these moves keep the neighbours of `b` and `e`.
 */
class VisualInsightPositionTest {

    private val deck = DeckDocument(
        id = "visual-positions",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf("a", "b", "c", "d", "e", "f").map { SlideSpec(id = it) },
    )

    /** The places of the findings on `b` and `e`, in the order of the list, when [slides] is the order at the end of the critique. */
    private fun placesAfter(vararg slides: String): List<Pair<String, Int>> {
        val controller = DocumentDeckLintController(DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded))
        try {
            val findings = listOf("b" to 1, "e" to 4).map { (id, index) ->
                val draft = DocumentLintIssue(
                    id = "visual-insight:$id", code = VisualCritiqueCheckIds.FOCAL_POINT, severity = LintSeverity.Insight,
                    source = DocumentLintSource.VisualInsight, slideIndex = index, slideId = id, themeName = "dark",
                    title = "Focal point", detail = "Focal point.",
                )
                val content = visualInsightContentFingerprint(deck, draft, controller.engine.specimens, controller::assetFingerprints)
                draft.copy(evaluatedContentFingerprint = assertNotNull(content))
            }
            controller.store.edit("Move") { doc -> doc.copy(slides = slides.map { id -> doc.slides.first { it.id == id } }) }
            controller.replaceVisualInsights(findings)
            return controller.issues.map { it.slideId to it.slideIndex }
        } finally {
            controller.close()
        }
    }

    @Test
    fun `findings are listed at the new places of slides that moved`() =
        assertEquals(listOf("e" to 1, "b" to 4), placesAfter("d", "e", "f", "a", "b", "c"))

    @Test
    fun `findings keep their places when no slide moved`() =
        assertEquals(listOf("b" to 1, "e" to 4), placesAfter("a", "b", "c", "d", "e", "f"))

    @Test
    fun `a finding on a deleted slide goes`() = assertEquals(listOf("e" to 3), placesAfter("a", "c", "d", "e", "f"))
}
