package dev.sebastiano.ciacola.inspector.design

import dev.sebastiano.ciacola.core.fonts.FontAxisCatalog
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.inspector.element.documentFontAxisCatalog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What a font picker hands to the font sheets, and what the deck's axis catalog knows about a font. */
class FontSheetPickerFamilyTest {

    private fun deck(fonts: List<DeckFontDeclaration> = emptyList()) = DeckDocument(
        id = "d",
        defaultTheme = "dark",
        fonts = fonts,
        themes = mapOf(
            "dark" to DeckThemeSpec(
                preset = "stageDark",
                typography = mapOf(
                    "hero" to TextStyleOverride(font = "Bitter"),
                    "title" to TextStyleOverride(font = "Lora"),
                    "code" to TextStyleOverride(font = "Fira Code"),
                ),
            ),
        ),
        slides = listOf(SlideSpec(id = "s1")),
    )

    @Test
    fun `the sheet gets the font of the role that the picker edits`() {
        val c = DocumentThemeInspectorController(DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded))
        assertEquals("Bitter", c.fontSheetTarget("hero").family)
        assertEquals("Lora", c.fontSheetTarget("title").family)
        assertEquals("Fira Code", c.fontSheetTarget("codeCompact").family, "the font that comes from Code")
        assertEquals("Inter", c.fontSheetTarget("heading").family, "the theme's default font")
    }

    @Test
    fun `the deck's catalog does not know a font that is not there`() {
        val missing = DeckFontDeclaration("Missing", src = "fonts/no-such-file.ttf", weight = 400)
        // Installed on a Mac and missing elsewhere: Studio does not read the axes of a system font.
        val system = DeckFontDeclaration("Helvetica", system = true)
        val document = deck(listOf(missing, system))
        val catalog: FontAxisCatalog = documentFontAxisCatalog({ document }, { null })
        assertNull(catalog.knownAxesFor("Missing", false))
        assertNull(catalog.knownAxesFor("Helvetica", false))
        assertNull(catalog.knownAxesFor("Undeclared", false))
        assertNull(catalog.knownAxesFor(null, false))
        assertEquals(emptyList(), catalog.axesFor("Missing", false))
    }
}
