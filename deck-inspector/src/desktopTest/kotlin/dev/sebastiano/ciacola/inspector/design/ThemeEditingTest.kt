package dev.sebastiano.ciacola.inspector.design

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlidePaletteSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.resolveDeckTheme
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.element.setKeymapContent
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Theme edits write only what the author changed, to the theme the author sees. */
@OptIn(ExperimentalTestApi::class)
class ThemeEditingTest {

    private val dark = DeckThemeSpec(preset = "stageDark")
    private val light = DeckThemeSpec(preset = "keynoteLight")

    private fun deck(
        themes: Map<String, DeckThemeSpec> = mapOf("dark" to dark),
        defaultTheme: String? = "dark",
        palettes: Map<String, SlidePaletteSpec> = emptyMap(),
        slides: List<SlideSpec> = listOf(SlideSpec(id = "s1")),
    ) = DeckDocument(id = "d", title = "D", themes = themes, defaultTheme = defaultTheme, palettes = palettes, slides = slides)

    private fun store(document: DeckDocument) = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)

    private fun ComposeUiTest.show(controller: DocumentThemeInspectorController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 900.dp)) { DocumentThemeInspectorUi(controller = controller) }
            }
        }
        waitForIdle()
    }

    // --- Fields and gestures ------------------------------------------------------------------------

    @Test
    fun `entering and leaving a hex field keeps the colour as the deck spells it`() = runComposeUiTest {
        val store = store(deck(themes = mapOf("dark" to dark.copy(colors = mapOf("accent" to "#ff8800")))))
        show(DocumentThemeInspectorController(store))
        onNodeWithTag("ciacola-doc-theme-color-accent", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-doc-theme-color-secondary", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("#ff8800", store.document.themes.getValue("dark").colors["accent"])
        assertFalse(store.canUndo, "nothing was typed, so there is nothing to undo")
    }

    @Test
    fun `dragging a colour back to its start leaves it inherited`() {
        val store = store(deck())
        val controller = DocumentThemeInspectorController(store)
        val inherited = DocumentThemeResolver.resolveThemeColorMap(dark).getValue("accent").toHexString()
        assertTrue(controller.beginGesture("Drag"))
        controller.setThemeColor("accent", "#112233", useActiveGesture = true)
        assertEquals("#112233", store.document.themes.getValue("dark").colors["accent"])
        controller.setThemeColor("accent", inherited, useActiveGesture = true)
        controller.commitGesture()
        assertEquals(dark, store.document.themes["dark"])
        assertFalse(store.canUndo)
    }

    @Test
    fun `dragging a type size or the motion duration back to its start leaves it inherited`() {
        val store = store(deck())
        val controller = DocumentThemeInspectorController(store)
        val size = themeRoleStyle("body", dark).size
        assertTrue(controller.beginGesture("Drag"))
        controller.updateTypographyRole("body", useActiveGesture = true) { it.copy(size = size + 10) }
        controller.updateTypographyRole("body", useActiveGesture = true) { it.copy(size = size) }
        controller.commitGesture()
        assertEquals(dark, store.document.themes["dark"], "type size")

        assertTrue(controller.beginGesture("Drag"))
        controller.setMotionDefaultDurationMs(900, useActiveGesture = true)
        controller.setMotionDefaultDurationMs(DEFAULT_THEME_MOTION_DURATION_MS, useActiveGesture = true)
        controller.commitGesture()
        assertEquals(dark, store.document.themes["dark"], "motion duration")
        assertFalse(store.canUndo)
    }

    @Test
    fun `an inherited type size reads in the unit a theme size is written in`() {
        val stage = resolveDeckTheme(deck()).typography.body.fontSize.value * DocumentRenderConfig().baseDensity
        assertEquals(60.0, stage.toDouble(), "the stage draws body text at 60 units")
        assertEquals(60.0, themeRoleStyle("body", dark).size)
        assertEquals(-2.0, themeRoleStyle("title", dark).tracking)
        assertEquals(40.0, themeRoleStyle("body", dark.copy(typography = mapOf("body" to TextStyleOverride(size = 40.0)))).size)
    }

    // --- Which theme an edit goes to ----------------------------------------------------------------

    @Test
    fun `undoing a copied theme does not leave it active`() {
        val store = store(deck())
        val controller = DocumentThemeInspectorController(store)
        assertTrue(controller.copyThemesFromDocument(deck(themes = mapOf("light" to light), defaultTheme = "light")))
        controller.selectTheme("light")
        store.undo()
        assertEquals("dark", controller.activeThemeName)
        assertTrue(controller.setThemeColor("accent", "#112233"))
        assertEquals(setOf("dark"), store.document.themes.keys, "the edit does not bring the theme back")
        assertEquals("#112233", store.document.themes.getValue("dark").colors["accent"])
    }

    @Test
    fun `an outside edit that renames the active theme moves editing to the default theme`() {
        val store = store(deck(themes = mapOf("dark" to dark, "light" to light)))
        val controller = DocumentThemeInspectorController(store, initialThemeName = "light")
        assertEquals("light", controller.activeThemeName)
        store.applyExternalChange(deck(themes = mapOf("day" to light, "dark" to dark)))
        assertEquals("dark", controller.activeThemeName)
    }

    @Test
    fun `editing the second theme of a deck without a default does not change the theme it shows`() {
        val store = store(deck(themes = mapOf("dark" to dark, "light" to light), defaultTheme = null))
        val controller = DocumentThemeInspectorController(store)
        controller.selectTheme("light")
        assertTrue(controller.setThemeColor("accent", "#112233"))
        assertTrue(controller.setTypographyFamily("body", "Roboto"))
        assertEquals("#112233", store.document.themes.getValue("light").colors["accent"])
        assertEquals("Roboto", store.document.themes.getValue("light").typography["body"]?.font)
        assertNull(store.document.defaultTheme)
    }

    @Test
    fun `copying themes into a deck without a default keeps the theme it shows`() {
        val store = store(deck(defaultTheme = null))
        val controller = DocumentThemeInspectorController(store)
        assertTrue(controller.copyThemesFromDocument(deck(themes = mapOf("light" to light), defaultTheme = "light")))
        assertEquals("dark", DocumentThemeResolver.resolveActiveThemeName(store.document))
    }

    @Test
    fun `the first edit of a deck with no themes still writes its theme and default`() {
        val store = store(deck(themes = emptyMap(), defaultTheme = null))
        val controller = DocumentThemeInspectorController(store)
        assertTrue(controller.setThemeColor("accent", "#112233"))
        assertEquals("stageDark", store.document.defaultTheme)
        assertEquals("#112233", store.document.themes.getValue("stageDark").colors["accent"])
    }

    // --- Palettes -----------------------------------------------------------------------------------

    @Test
    fun `adding a palette never replaces another one`() {
        val warm = SlidePaletteSpec(accent = "#FF8800")
        val store = store(deck(palettes = mapOf("palette-2" to warm)))
        val controller = DocumentThemeInspectorController(store)
        assertTrue(controller.addNewPalette())
        assertEquals(warm, store.document.palettes["palette-2"])
        assertEquals(2, store.document.palettes.size)
        assertEquals(SlidePaletteSpec(), store.document.palettes[controller.selectedPaletteName])
    }

    @Test
    fun `removing a palette also clears it from its slides in one undo step`() {
        val before = deck(
            palettes = mapOf("warm" to SlidePaletteSpec(accent = "#FF8800"), "cool" to SlidePaletteSpec()),
            slides = listOf(SlideSpec(id = "s1", palette = "warm"), SlideSpec(id = "s2", palette = "cool")),
        )
        val store = store(before)
        assertTrue(DocumentThemeInspectorController(store).removePalette("warm"))
        assertEquals(listOf(null, "cool"), store.document.slides.map { it.palette })
        store.undo()
        assertEquals(before, store.document)
    }

    // --- Colours as the stage draws them ------------------------------------------------------------

    @Test
    fun `theme colours show every value the stage reads`() {
        val colors = linkedMapOf("accent" to "#F80", "warning" to "secondary", "secondary" to "rgb(18, 52, 86)")
        val theme = dark.copy(colors = colors)
        val resolved = DocumentThemeResolver.resolveThemeColorMap(theme)
        assertEquals(Color(0xFFFF8800), resolved["accent"], "a short literal")
        assertEquals(0xFF123456, resolved.getValue("secondary").toArgbLong(), "an rgb() literal")
        assertEquals(0xFF123456, resolved.getValue("warning").toArgbLong(), "a token listed before the one it names")
        assertEquals(colors.keys, modifiedThemeColorKeys(theme), "each one can be reset")
    }

    @Test
    fun `text colours follow the slide palette as the stage does`() {
        val palette = SlidePaletteSpec(canvas = "#010203", ink = "#ABCDEF", accent = "#F80")
        assertEquals(Color(0xFFABCDEF), DocumentThemeResolver.resolveColor("foreground", palette, dark))
        assertEquals(Color(0xFF010203), DocumentThemeResolver.resolveColor("background", palette, dark))
        assertEquals(Color(0xFFFF8800), DocumentThemeResolver.resolveColor("accent", palette, dark))
        assertEquals(Color(0xFFABCDEF), DocumentThemeResolver.resolveColor("palette.ink", palette, dark))
    }

    @Test
    fun `a palette colour that names a theme colour has a swatch`() = runComposeUiTest {
        show(DocumentThemeInspectorController(store(deck(palettes = mapOf("warm" to SlidePaletteSpec(canvas = "surface"))))))
        onNodeWithTag("ciacola-doc-theme-tab-palettes", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-doc-palette-swatch-canvas", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-doc-palette-swatch-canvas-unset", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("ciacola-doc-palette-swatch-ink-unset", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `Background edits and resets the canvas colour of the theme`() {
        val store = store(deck(themes = mapOf("dark" to dark.copy(colors = mapOf("canvas" to "#594548", "ink" to "#EBEDEC")))))
        val controller = DocumentThemeInspectorController(store)
        fun canvas() = DocumentThemeResolver.resolveColor("canvas", null, controller.currentThemeSpec())
        assertEquals(Color(0xFF594548), DocumentThemeResolver.resolveThemeColorMap(controller.currentThemeSpec())["background"])
        assertEquals(setOf("background", "foreground"), modifiedThemeColorKeys(controller.currentThemeSpec()))

        assertTrue(controller.setThemeColor("background", "#112233"))
        assertEquals(Color(0xFF112233), canvas(), "slides draw the edited colour")

        store.undo()
        assertTrue(controller.resetThemeColor("background"))
        assertEquals(DocumentThemeResolver.resolveThemeColorMap(dark)["background"], canvas())
        assertEquals(mapOf("ink" to "#EBEDEC"), controller.currentThemeSpec().colors)
    }
}
