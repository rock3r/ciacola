package dev.sebastiano.ciacola.core.fonts.sheets

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.pairing.FontRole
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** Use pairing sets the fonts that the bar shows, and the previews show the files that it adds. */
class PairFontsShownFontsTest {
    private val deck = mapOf(FontRole.Display to "Inter", FontRole.Body to "Inter", FontRole.Code to "JetBrains Mono")

    /** A pairing that the engine suggested while only Display was locked. */
    private val older = mapOf(FontRole.Display to "Inter", FontRole.Body to "Lora", FontRole.Code to "Fira Code")

    @Test
    fun `a font that the author locks wins over the pairing of an older state`() {
        val picked = PairFontsState.initial(deck).showingKit(older).withFamily(FontRole.Body, "Bitter")
        assertEquals("Bitter", picked.families[FontRole.Body], "the bar shows the pick")

        assertEquals("Bitter", picked.rolesFor(older)[FontRole.Body])
        assertEquals("Bitter", picked.appliedRoles(older)[FontRole.Body])
        assertEquals("Fira Code", picked.appliedRoles(older)[FontRole.Code], "an open role still takes the pairing's font")
    }

    @Test
    fun `a suggestion that gets locked keeps the font of the bar`() {
        val locked = PairFontsState.initial(deck).showingKit(older).toggleLock(FontRole.Body)
        val other = older + (FontRole.Body to "Merriweather")

        assertEquals("Lora", locked.rolesFor(other)[FontRole.Body])
        assertEquals("Lora", locked.appliedRoles(other)[FontRole.Body])
    }

    @Test
    fun `a preview draws the new files of a family that the deck declares as a system font`() {
        val document = DeckDocument(
            id = "preview",
            title = "Preview",
            fonts = listOf(
                DeckFontDeclaration(family = "Inter", src = "fonts/Inter-Regular.ttf"),
                DeckFontDeclaration(family = "lobster", system = true, fallback = "Inter"),
            ),
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            defaultTheme = "dark",
            slides = listOf(SlideSpec(id = "a")),
        )
        val face = DeckFontDeclaration(family = "Lobster", src = "fonts/lobster/Lobster-Regular.ttf", weight = 400)
        val roles = mapOf(FontRole.Display to "lobster", FontRole.Body to "Inter", FontRole.Code to "Inter")

        val sample = assertNotNull(FontSheetPreviewDocuments.sample(document, roles, mapOf("Lobster" to listOf(face)), themeName = null))

        assertEquals(listOf(face), sample.fonts.filter { it.family.equals("lobster", ignoreCase = true) })
        assertEquals("Lobster", sample.themes.values.single().typography["title"]?.font)
    }
}
