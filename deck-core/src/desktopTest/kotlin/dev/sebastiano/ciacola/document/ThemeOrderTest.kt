package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** A deck without `defaultTheme` opens in its first theme, so saving it must not change which one is first. */
class ThemeOrderTest {

    private fun deck(defaultTheme: String?) = DeckDocument(
        id = "themes",
        themes = linkedMapOf("light" to DeckThemeSpec(preset = "keynoteLight"), "dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = defaultTheme,
        slides = listOf(SlideSpec(id = "s")),
    )

    private fun saved(document: DeckDocument): DeckDocument =
        assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(CanonicalJson.print(document))).document

    @Test
    fun `a deck without a default theme keeps its first theme when it is saved`() {
        val once = saved(deck(defaultTheme = null))
        assertEquals(listOf("light", "dark"), once.themes.keys.toList())
        assertEquals(CanonicalJson.print(once), CanonicalJson.print(saved(once)))
    }

    @Test
    fun `a deck with a default theme saves its themes sorted by name`() {
        assertEquals(listOf("dark", "light"), saved(deck(defaultTheme = "light")).themes.keys.toList())
    }
}
