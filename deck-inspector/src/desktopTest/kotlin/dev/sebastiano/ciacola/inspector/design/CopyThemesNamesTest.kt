package dev.sebastiano.ciacola.inspector.design

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlidePaletteSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextStyleOverride
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Themes and palettes copied from another deck, when this deck already uses their names. */
class CopyThemesNamesTest {

    private val dark = DeckThemeSpec(preset = "stageDark")
    private val light = DeckThemeSpec(preset = "keynoteLight")
    private val mine = SlidePaletteSpec(canvas = "#FFFFFF", ink = "#111111")
    private val theirs = SlidePaletteSpec(canvas = "#FFF3D6", ink = "#222222")
    private val other = SlidePaletteSpec(canvas = "#001122", ink = "#EEEEEE")

    private fun deck(
        palettes: Map<String, SlidePaletteSpec> = emptyMap(),
        themes: Map<String, DeckThemeSpec> = mapOf("dark" to dark),
        defaultTheme: String? = "dark",
    ) = DeckDocument(
        id = "d",
        title = "D",
        themes = themes,
        defaultTheme = defaultTheme,
        palettes = palettes,
        slides = listOf(SlideSpec(id = "s1", palette = "paper".takeIf { it in palettes })),
    )

    private fun source(
        palettes: Map<String, SlidePaletteSpec> = emptyMap(),
        themes: Map<String, DeckThemeSpec> = mapOf("light" to light),
    ) = DeckDocument(id = "other", title = "Other", themes = themes, palettes = palettes)

    private val store = DeckDocumentStore(deck(mapOf("paper" to mine)), initialLoad = DeckLoadState.Loaded)
    private val controller = DocumentThemeInspectorController(store)

    private fun copy(source: DeckDocument, into: DocumentThemeInspectorController = controller) =
        assertTrue(into.copyThemesFromDocument(source, includePalettes = true), into.lastCopyStatus)

    @Test
    fun `a copied palette with a taken name gets a new one and the slides keep theirs`() {
        val before = store.document
        copy(source(mapOf("paper" to theirs)))
        assertEquals(mapOf("paper" to mine, "paper-2" to theirs), store.document.palettes)
        assertEquals("paper", store.document.slides.single().palette)
        assertEquals(
            "Copied 1 theme and 1 palette from 'other'. " +
                "Copied palettes with a new name, because the old one was taken: Paper is now Paper 2.",
            controller.lastCopyStatus,
        )

        val after = store.document
        controller.performUndo()
        assertEquals(before, store.document)
        assertFalse(store.canUndo, "one undo step")
        assertNull(controller.lastCopyStatus)
        controller.performRedo()
        assertEquals(after, store.document)
    }

    @Test
    fun `the new name is one that no palette of either deck has`() {
        copy(source(mapOf("paper" to theirs, "paper-2" to other)))
        assertEquals(mapOf("paper" to mine, "paper-3" to theirs, "paper-2" to other), store.document.palettes)
    }

    @Test
    fun `a second copy of the same deck changes nothing and says so`() {
        val source = source(mapOf("paper" to theirs, "paper-2" to other))
        copy(source)
        val once = store.document
        copy(source)
        assertEquals(once, store.document)
        assertEquals("This deck already has the themes and palettes of 'other'.", controller.lastCopyStatus)
        controller.performUndo()
        assertFalse(store.canUndo, "the second copy is no undo step")
    }

    @Test
    fun `a second copy finds its palette after one with a lower number was deleted`() {
        val store = DeckDocumentStore(deck(mapOf("paper" to mine, "paper-2" to other)), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentThemeInspectorController(store)
        copy(source(mapOf("paper" to theirs)), controller)
        assertEquals(theirs, store.document.palettes["paper-3"])
        assertTrue(store.edit("Delete palette") { it.copy(palettes = it.palettes - "paper-2") })
        val before = store.document
        copy(source(mapOf("paper" to theirs)), controller)
        assertEquals(before, store.document)
        assertEquals("This deck already has the themes and palettes of 'other'.", controller.lastCopyStatus)
    }

    @Test
    fun `an identical palette is not added again`() {
        copy(source(mapOf("paper" to mine, "night" to other)))
        assertEquals(mapOf("paper" to mine, "night" to other), store.document.palettes)
        assertEquals("Copied 1 theme and 1 palette from 'other'. This deck already had the rest.", controller.lastCopyStatus)
    }

    @Test
    fun `a deck with palettes only does not report themes`() {
        copy(source(mapOf("night" to other, "sand" to theirs), themes = emptyMap()))
        assertEquals("Copied 2 palettes from 'other'.", controller.lastCopyStatus)
    }

    @Test
    fun `the status names the themes that were replaced and not the identical ones`() {
        val store = DeckDocumentStore(deck(themes = mapOf("dark" to dark, "light" to light)), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentThemeInspectorController(store)
        val changed = dark.copy(colors = mapOf("accent" to "#112233"))
        copy(source(themes = mapOf("dark" to changed, "light" to light, "night" to dark)), controller)
        assertEquals(mapOf("dark" to changed, "light" to light, "night" to dark), store.document.themes)
        assertEquals(
            "Copied 2 themes from 'other'. This deck already had the rest. Replaced themes with the same name: Dark.",
            controller.lastCopyStatus,
        )
    }

    @Test
    fun `a theme that only spells a font in another way is not called replaced`() {
        fun themed(font: String) = mapOf("dark" to dark.copy(typography = mapOf("code" to TextStyleOverride(font = font))))
        fun declared(font: String) = listOf(DeckFontDeclaration(family = font, src = "fonts/JetBrainsMono-Regular.ttf", weight = 400))
        val before = deck(themes = themed("JetBrains Mono")).copy(fonts = declared("JetBrains Mono"))
        val store = DeckDocumentStore(before, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentThemeInspectorController(store)
        copy(source(themes = themed("JetBrainsMono")).copy(fonts = declared("JetBrainsMono")), controller)
        assertEquals(before, store.document)
        assertEquals("This deck already has the themes of 'other'.", controller.lastCopyStatus)
    }

    @Test
    fun `copying only palettes leaves a deck without a default theme as it is`() {
        val store = DeckDocumentStore(deck(defaultTheme = null), initialLoad = DeckLoadState.Loaded)
        copy(source(mapOf("night" to other), themes = emptyMap()), DocumentThemeInspectorController(store))
        assertNull(store.document.defaultTheme)
        assertEquals(mapOf("night" to other), store.document.palettes)
    }

    @Test
    fun `the same themes in another order leave the theme that the deck shows`() {
        val before = deck(themes = linkedMapOf("dark" to dark, "light" to light), defaultTheme = null)
        val store = DeckDocumentStore(before, initialLoad = DeckLoadState.Loaded)
        val reordered = source(mapOf("night" to other), themes = linkedMapOf("light" to light, "dark" to dark))
        assertTrue(
            DocumentThemeInspectorController(store).copyThemesFromDocument(reordered, includePalettes = true, replaceExisting = true),
        )
        assertEquals(mapOf("night" to other), store.document.palettes)
        assertEquals(listOf("dark", "light"), store.document.themes.keys.toList())
        assertNull(store.document.defaultTheme)
    }
}
