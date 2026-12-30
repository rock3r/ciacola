package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontDeckEdit
import dev.sebastiano.ciacola.core.fonts.pairing.FontRole
import kotlin.test.Test
import kotlin.test.assertEquals

/** A font edit of a theme keeps the letter case in which the deck file writes a built-in text style. */
class TextStyleSpellingTest {
    private val fonts = listOf(DeckFontDeclaration(family = "Fira Code", src = "fonts/FiraCode.ttf", weight = 400))

    @Test
    fun `the font goes into the style that the file has`() {
        val typography = mapOf("Title" to TextStyleOverride(font = "Inter", size = 90.0, weight = 700))
        assertEquals(
            mapOf("Title" to TextStyleOverride(font = "Fira Code", size = 90.0, weight = 700)),
            FontChange.setRoleFont(typography, "title", "Fira Code", fonts),
        )
    }

    @Test
    fun `a font kit writes no second Code style`() {
        val typography = mapOf("Code" to TextStyleOverride(size = 30.0), "CodeCompact" to TextStyleOverride(font = "Inter"))
        val deck = DeckDocument(
            id = "d",
            defaultTheme = "dark",
            fonts = fonts,
            themes = mapOf("dark" to DeckThemeSpec(typography = typography)),
            slides = listOf(SlideSpec(id = "s1")),
        )
        val edited = GoogleFontDeckEdit.apply(deck, emptyMap(), mapOf(FontRole.Code to "Fira Code"))
        assertEquals(
            mapOf("Code" to TextStyleOverride(font = "Fira Code", size = 30.0), "codeEmphasis" to TextStyleOverride(font = "Fira Code")),
            edited.themes.getValue("dark").typography,
        )
    }

    @Test
    fun `a style with its usual name and a theme's own style stay as they are`() {
        val own = TextStyleOverride(size = 20.0)
        val typography = mapOf("title" to TextStyleOverride(size = 90.0), "Quote" to own)
        assertEquals("title", typography.styleKey("title"))
        assertEquals("body", typography.styleKey("body"), "a style that the theme does not set")
        assertEquals("quote", typography.styleKey("quote"), "the name of an own style is exact")
        assertEquals(typography, typography.withoutStyle("quote"))
        assertEquals(mapOf("Quote" to own), typography.withoutStyle("title"))
        assertEquals(
            mapOf("title" to TextStyleOverride(font = "Fira Code", size = 90.0), "Quote" to own),
            FontChange.setRoleFont(typography, "title", "Fira Code", fonts),
        )
    }
}
