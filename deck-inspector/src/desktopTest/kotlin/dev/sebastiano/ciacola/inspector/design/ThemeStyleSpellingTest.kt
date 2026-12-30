package dev.sebastiano.ciacola.inspector.design

import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import kotlin.test.Test
import kotlin.test.assertEquals

/** The Type tab edits the text style that the stage draws, also when the deck file writes `Title` for `title`. */
class ThemeStyleSpellingTest {
    private val title = TextStyleOverride(font = "Inter", size = 90.0, weight = 700)

    private fun controller(vararg typography: Pair<String, TextStyleOverride>) = DocumentThemeInspectorController(
        DeckDocumentStore(
            DeckDocument(
                id = "d",
                defaultTheme = "dark",
                fonts = BundledFontCatalog.Inter + BundledFontCatalog.Roboto,
                themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", typography = mapOf(*typography))),
                slides = listOf(SlideSpec(id = "s1")),
            ),
            initialLoad = DeckLoadState.Loaded,
        ),
    )

    private val DocumentThemeInspectorController.typography get() = currentThemeSpec().typography

    @Test
    fun `a new size keeps the other values of the style`() {
        val controller = controller("Title" to title)
        controller.updateTypographyRole("title") { it.copy(size = 100.0) }
        assertEquals(mapOf("Title" to title.copy(size = 100.0)), controller.typography)
    }

    @Test
    fun `a new font keeps the other values of the style`() {
        val controller = controller("Title" to title)
        controller.setTypographyFamily("title", "Roboto")
        assertEquals(mapOf("Title" to title.copy(font = "Roboto")), controller.typography)
    }

    @Test
    fun `the style counts as changed, and a reset removes it`() {
        val controller = controller("Title" to title, "eyebrow" to TextStyleOverride(size = 12.0))
        assertEquals(setOf("title", "eyebrow"), modifiedTypographyRoles(controller.currentThemeSpec()))
        controller.resetTypographyRole("title")
        assertEquals(mapOf("eyebrow" to TextStyleOverride(size = 12.0)), controller.typography)
    }

    @Test
    fun `Code Compact takes the font and the axes of Code`() {
        val theme = DeckThemeSpec(preset = "stageDark", typography = mapOf("Code" to TextStyleOverride(font = "Roboto", axes = mapOf("wdth" to 80.0))))
        assertEquals("Roboto", themeRoleStyle("codeCompact", theme).font)
        assertEquals(80.0, DocumentThemeResolver.resolveTypographyAxes("codeCompact", theme)["wdth"])
    }

    @Test
    fun `a style with its usual name works as before`() {
        val controller = controller("title" to title)
        controller.updateTypographyRole("title") { it.copy(size = 100.0) }
        controller.updateTypographyRole("body") { it.copy(size = 33.0) }
        assertEquals(mapOf("title" to title.copy(size = 100.0), "body" to TextStyleOverride(size = 33.0)), controller.typography)
        controller.resetTypographyRole("title")
        assertEquals(setOf("body"), controller.typography.keys)
    }
}
