package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DocumentIssue
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.IssueSeverity
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

/**
 * An issue belongs to the slide whose whole id its address starts with. Duplicate Slide names the copy
 * of `hub` `hub-copy`, so one slide id is often the start of another one.
 */
class IssueSlideMatchTest {

    private fun slide(id: String, font: String) = SlideSpec(
        id = id,
        nodes = listOf(
            NodeSpec(
                id = "caption",
                frame = FrameSpec(x = 200.0, y = 200.0, w = 800.0),
                text = TextPayload(value = RichTextValue.Plain("Caption"), font = font, size = 48.0),
            ),
        ),
    )

    private fun deck(copyFont: String) = DeckDocument(
        id = "issue-slide-match",
        defaultTheme = "dark",
        fonts = listOf(DeckFontDeclaration(family = "Inter", system = true)),
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(slide("hub", "Inter"), slide("hub-copy", copyFont)),
    )

    private fun List<DocumentLintIssue>.fontSlides() = filter { it.code == "UNKNOWN_FONT" }.map { it.slideIndex to it.slideId }

    @Test
    fun aDeckCheckPutsAnIssueOnTheSlideThatHasIt() = runBlocking {
        DocumentDeckLintEngine().use { engine ->
            val issues = engine.lintFullDeck(deck("Missing Font"), includeStructuralInsights = false).issues
            assertEquals(listOf(1 to "hub-copy"), issues.fontSlides())
        }
    }

    @Test
    fun aSlideCheckListsOnlyTheIssuesOfThatSlide() = runBlocking {
        DocumentDeckLintEngine().use { engine ->
            val doc = deck("Missing Font")
            assertEquals(emptyList(), engine.lintSingleSlide(doc, 0, includeStructuralInsights = false).issues.fontSlides())
            assertEquals(
                listOf(1 to "hub-copy"),
                engine.lintSingleSlide(doc, 1, includeStructuralInsights = false).issues.fontSlides(),
            )
        }
    }

    @Test
    fun aFixedIssueLeavesTheListWhenItsSlideIsCheckedAgain() = runBlocking {
        val store = DeckDocumentStore(deck("Missing Font"), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(store)
        try {
            controller.startFullDeckAudit(scope = this, themeNames = listOf("dark")).join()
            assertEquals(1, controller.allIssues.fontSlides().size)
            store.edit("Use a declared font") { deck("Inter") }
            controller.lintSlideNow(slideIndex = 1, themeNames = listOf("dark"))
            assertEquals(emptyList(), controller.allIssues.fontSlides())
        } finally {
            controller.close()
        }
    }

    @Test
    fun anAddressMatchesAWholeSlideId() {
        val doc = deck("Inter")
        fun match(address: String) = DocumentIssue(IssueSeverity.LintWarning, "TEST", address, "Test.").slideIndexIn(doc)
        val expected = mapOf(
            "hub" to 0,
            "hub/caption#fade" to 0,
            "hub@beat1" to 0,
            "hub->hub-copy/caption" to 0,
            "hub-copy" to 1,
            "hub-copy/caption" to 1,
            "hub-copy->hub/caption" to 1,
            "hub-2/caption" to null,
            "<root>/themes/hub/title" to null,
        )
        assertEquals(expected, expected.mapValues { (address, _) -> match(address) })
    }
}
