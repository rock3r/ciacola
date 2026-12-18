package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextStyleOverride
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * The Issues panel checks the slide on stage. A theme role that names a font the deck does not
 * declare is a deck-wide error (`<root>/themes/…`), and the slide check lists it too: before, only
 * a full deck check did, so the text fell back to another font with no issue shown.
 */
class DeckWideIssuesInSlideCheckTest {

    private fun slide(id: String) = SlideSpec(
        id = id,
        nodes = listOf(
            NodeSpec(
                id = "$id-caption",
                frame = FrameSpec(x = 100.0, y = 100.0, w = 800.0),
                text = TextPayload(value = RichTextValue.Plain("Missing font text"), style = "caption"),
            ),
        ),
    )

    private val doc = DeckDocument(
        id = "deck-wide-font",
        defaultTheme = "dark",
        fonts = listOf(DeckFontDeclaration(family = "Inter", system = true)),
        themes = mapOf(
            "dark" to DeckThemeSpec(
                preset = "stageDark",
                typography = mapOf("caption" to TextStyleOverride(font = "Missing Theme Font")),
            ),
        ),
        slides = listOf(slide("s1"), slide("s2")),
    )

    @Test
    fun anUndeclaredThemeFontShowsInTheCheckOfEverySlide() = runBlocking {
        DocumentDeckLintEngine().use { engine ->
            for (index in doc.slides.indices) {
                val issues = engine.lintSingleSlide(doc, index, includeStructuralInsights = false).issues
                val font = issues.filter { it.code == "UNKNOWN_FONT" }
                assertEquals(1, font.size, "slide ${index + 1} lists the undeclared theme font once: $issues")
                assertEquals(LintSeverity.Error, font.single().severity)
                assertTrue("Missing Theme Font" in font.single().detail, font.single().detail)
                assertEquals(index, font.single().slideIndex, "it belongs to the slide that was checked")
            }
        }
    }

    @Test
    fun theFullDeckCheckListsItOnce() = runBlocking {
        DocumentDeckLintEngine().use { engine ->
            val issues = engine.lintFullDeck(doc, includeStructuralInsights = false).issues
            assertEquals(1, issues.count { it.code == "UNKNOWN_FONT" }, "got: $issues")
        }
    }
}
