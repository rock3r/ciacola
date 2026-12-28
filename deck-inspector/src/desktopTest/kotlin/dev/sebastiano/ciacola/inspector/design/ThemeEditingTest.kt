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
import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.HistoryActionNames
import dev.sebastiano.ciacola.document.SlidePaletteSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.document.packDeck
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.documentFontFile
import dev.sebastiano.ciacola.document.render.resolveDeckTheme
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.element.setKeymapContent
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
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

    // --- Fonts of copied themes ---------------------------------------------------------------------

    private val root: Path = Files.createTempDirectory("ciacola-copy-themes")

    @AfterTest
    fun cleanUp() {
        root.toFile().deleteRecursively()
    }

    private val acme = DeckFontDeclaration(family = "Acme", src = "fonts/acme/Acme.ttf")

    /** A deck whose one theme, `light`, names [families], one per role. */
    private fun source(vararg families: String, fonts: List<DeckFontDeclaration>) = deck(
        themes = mapOf(
            "light" to light.copy(
                typography = listOf("title", "body", "code").zip(families) { role, family -> role to TextStyleOverride(font = family) }.toMap(),
            ),
        ),
        defaultTheme = "light",
    ).copy(id = "other", fonts = fonts)

    private fun fontIssues(document: DeckDocument) =
        DeckDocumentCodec.validate(document).filter { it.code == "UNKNOWN_FONT" || it.code.startsWith("FONT_") }

    private fun copiedFont(store: DeckDocumentStore, role: String) =
        store.document.themes.getValue("light").typography.getValue(role).font

    /** Writes the Acme font file, with its license, next to the deck [id] in [dir]. */
    private fun writeAcme(dir: String, id: String, text: String): Path {
        val folder = root.resolve("$dir/$id.assets/fonts/acme").createDirectories()
        folder.resolve("OFL.txt").writeText("SIL OPEN FONT LICENSE")
        return folder.resolve("Acme.ttf").also { it.writeText(text) }
    }

    @Test
    fun `copied themes bring the fonts of every role in one undo step`() {
        val before = deck().copy(fonts = BundledFontCatalog.Inter)
        val store = store(before)
        val fonts = BundledFontCatalog.JetBrainsMono + BundledFontCatalog.Fredoka + BundledFontCatalog.Roboto
        assertTrue(DocumentThemeInspectorController(store).copyThemesFromDocument(source("Fredoka", "Inter", "JetBrains Mono", fonts = fonts)))

        assertEquals(BundledFontCatalog.Inter + BundledFontCatalog.Fredoka + BundledFontCatalog.JetBrainsMono, store.document.fonts)
        assertEquals(emptyList(), fontIssues(store.document))

        store.undo()
        assertEquals(before, store.document)
        assertFalse(store.canUndo, "one undo step")
    }

    @Test
    fun `a family the deck declares is kept, and the theme takes its spelling`() {
        val own = listOf(DeckFontDeclaration(family = "JetBrains Mono", src = "fonts/JetBrainsMono-Bold.ttf", weight = 700))
        val store = store(deck().copy(fonts = own))
        val theirs = listOf(DeckFontDeclaration(family = "JetBrainsMono", src = "fonts/JetBrainsMono-Regular.ttf", weight = 400))
        assertTrue(DocumentThemeInspectorController(store).copyThemesFromDocument(source("JetBrainsMono", fonts = theirs)))
        assertEquals(own, store.document.fonts)
        assertEquals("JetBrains Mono", copiedFont(store, "title"))
        assertEquals(emptyList(), fontIssues(store.document))
    }

    @Test
    fun `an installed font comes with its whole fallback chain`() {
        val store = store(deck().copy(fonts = BundledFontCatalog.Inter))
        val oscine = DeckFontDeclaration(family = "Oscine", system = true, fallback = "Georgia")
        val georgia = DeckFontDeclaration(family = "Georgia", system = true, fallback = "Fredoka")
        val fonts = listOf(oscine, georgia, BundledFontCatalog.Fredoka)
        assertTrue(DocumentThemeInspectorController(store).copyThemesFromDocument(source("Oscine", fonts = fonts)))
        assertEquals((BundledFontCatalog.Inter + fonts).toSet(), store.document.fonts.toSet())
        assertEquals(emptyList(), fontIssues(store.document))
    }

    @Test
    fun `an installed font without a working fallback is named and not declared`() {
        val store = store(deck().copy(fonts = BundledFontCatalog.Inter))
        val controller = DocumentThemeInspectorController(store)
        val fonts = listOf(DeckFontDeclaration(family = "Oscine", system = true, fallback = "Gone"))
        assertTrue(controller.copyThemesFromDocument(source("Oscine", fonts = fonts)))
        assertEquals(BundledFontCatalog.Inter, store.document.fonts)
        assertTrue("could not be copied: Oscine." in controller.lastCopyStatus.orEmpty(), controller.lastCopyStatus)
    }

    @Test
    fun `a deck without fonts gets the fonts of the themes and hears about its own missing ones`() {
        val own = dark.copy(typography = mapOf("title" to TextStyleOverride(font = "Roboto")))
        val store = store(deck(themes = mapOf("dark" to own)))
        val controller = DocumentThemeInspectorController(store)
        assertTrue(controller.copyThemesFromDocument(source("Fredoka", fonts = listOf(BundledFontCatalog.Fredoka))))
        assertEquals(listOf(BundledFontCatalog.Fredoka), store.document.fonts, "Roboto stays undeclared, so the deck's own text looks the same")
        assertTrue("does not declare: Roboto." in controller.lastCopyStatus.orEmpty(), controller.lastCopyStatus)
    }

    @Test
    fun `themes copied between two decks without fonts declare nothing`() {
        val store = store(deck())
        assertTrue(DocumentThemeInspectorController(store).copyThemesFromDocument(source("Fredoka", fonts = emptyList())))
        assertEquals(emptyList(), store.document.fonts)
        assertEquals(emptyList(), fontIssues(store.document))
    }

    @Test
    fun `an embedded font file is copied next to the deck with its license`() {
        writeAcme("theirs", "other", "acme")
        val deckFile = root.resolve("theirs/other.deck.json")
        deckFile.writeText(CanonicalJson.print(source("Acme", fonts = listOf(acme))))
        val mine = root.resolve("mine").createDirectories()
        val store = store(deck().copy(fonts = BundledFontCatalog.Inter))
        val controller = DocumentThemeInspectorController(store).apply { deckDir = { mine } }

        assertTrue(controller.copyThemesFromDeckFile(deckFile).isSuccess, controller.lastCopyStatus)
        assertEquals(BundledFontCatalog.Inter + acme, store.document.fonts)
        assertEquals("acme", mine.resolve("d.assets/fonts/acme/Acme.ttf").readText())
        assertTrue(Files.exists(mine.resolve("d.assets/fonts/acme/OFL.txt")))
        assertEquals(emptyList(), fontIssues(store.document))
    }

    /** Packs a deck with an embedded font into a `.ciacola` document, and deletes the files that it was made from. */
    private fun writeSourceDocument(): Path {
        writeAcme("theirs", "other", "acme")
        val deck = source("Acme", fonts = listOf(acme))
        val deckFile = root.resolve("theirs/other.deck.json")
        deckFile.writeText(CanonicalJson.print(deck))
        val document = root.resolve("Other talk.ciacola")
        packDeck(deckFile, Files.readAllBytes(deckFile), deck, document)
        root.resolve("theirs").toFile().deleteRecursively()
        return document
    }

    @Test
    fun `themes and their fonts are copied from a document`() {
        val document = writeSourceDocument()
        val mine = root.resolve("mine").createDirectories()
        val store = store(deck().copy(fonts = BundledFontCatalog.Inter))
        val controller = DocumentThemeInspectorController(store).apply { deckDir = { mine } }

        assertTrue(controller.copyThemesFromDeckFile(document, includePalettes = true).isSuccess, controller.lastCopyStatus)
        assertEquals(setOf("dark", "light"), store.document.themes.keys)
        assertEquals(BundledFontCatalog.Inter + acme, store.document.fonts)
        assertEquals("acme", mine.resolve("d.assets/fonts/acme/Acme.ttf").readText())
        assertTrue(Files.exists(mine.resolve("d.assets/fonts/acme/OFL.txt")))
        assertEquals(emptyList(), fontIssues(store.document))
    }

    @Test
    fun `a damaged document is named in plain words and changes nothing`() {
        val bytes = Files.readAllBytes(writeSourceDocument())
        val damaged = Files.write(root.resolve("Broken.ciacola"), bytes.copyOf(bytes.size / 2))
        val store = store(deck())
        val controller = DocumentThemeInspectorController(store)
        assertTrue(controller.copyThemesFromDeckFile(damaged).isFailure)
        assertEquals("Broken.ciacola is damaged or incomplete. Use another copy of it.", controller.lastCopyStatus)
        assertEquals(deck(), store.document)
    }

    @Test
    fun `the fonts of a document leave no temporary files`() {
        val folder = ThemeSourceDocument.open(writeSourceDocument()).use { source ->
            assertEquals("acme", source.assetsDir.resolve("fonts/acme/Acme.ttf").readText())
            source.assetsDir.parent
        }
        assertFalse(Files.exists(folder))
    }

    @Test
    fun `an embedded font is copied between the folders of two renamed decks`() {
        writeAcme("theirs", "other-2026", "acme")
        val deckFile = root.resolve("theirs/other-2026.deck.json")
        deckFile.writeText(CanonicalJson.print(source("Acme", fonts = listOf(acme))))
        val mine = root.resolve("mine/mine-2026.assets").createDirectories()
        val store = store(deck().copy(fonts = BundledFontCatalog.Inter))
        val controller = DocumentThemeInspectorController(store).apply {
            deckDir = { root.resolve("mine") }
            assetsDir = { mine }
        }

        assertTrue(controller.copyThemesFromDeckFile(deckFile).isSuccess, controller.lastCopyStatus)
        assertEquals(BundledFontCatalog.Inter + acme, store.document.fonts)
        assertEquals("acme", mine.resolve("fonts/acme/Acme.ttf").readText())
        assertFalse(Files.exists(root.resolve("mine/d.assets")), "no second assets folder appears")
    }

    @Test
    fun `an embedded font never replaces a different file`() {
        writeAcme("theirs", "other", "theirs")
        val ownFile = writeAcme("mine", "d", "mine")
        val store = store(deck().copy(fonts = listOf(DeckFontDeclaration(family = "Acme Old", src = acme.src))))
        val controller = DocumentThemeInspectorController(store).apply { deckDir = { root.resolve("mine") } }
        assertTrue(controller.copyThemesFromDocument(source("Acme", fonts = listOf(acme)), sourceDir = root.resolve("theirs")))
        assertEquals("mine", ownFile.readText())
        assertEquals("fonts/acme-2/Acme-2.ttf", store.document.fonts.last().src)
        assertEquals("theirs", root.resolve("mine/d.assets/fonts/acme-2/Acme-2.ttf").readText())
    }

    @Test
    fun `a copied font file does not take the place of a font the deck loads by its file name`() {
        root.resolve("theirs/other.assets").createDirectories().resolve("Acme.ttf").writeText("theirs")
        val mine = root.resolve("mine")
        mine.resolve("fonts/old").createDirectories().resolve("Acme.ttf").writeText("mine")
        val own = DeckFontDeclaration(family = "Acme Old", src = "fonts/old/Acme.ttf")
        val store = store(deck().copy(fonts = listOf(own)))
        val controller = DocumentThemeInspectorController(store).apply { deckDir = { mine } }
        val theirs = DeckFontDeclaration(family = "Acme", src = "Acme.ttf")
        assertTrue(controller.copyThemesFromDocument(source("Acme", fonts = listOf(theirs)), sourceDir = root.resolve("theirs")))
        assertEquals(listOf("mine", "theirs"), loadedFonts(store, mine))
    }

    @Test
    fun `a font is copied when another file with its name is at the top of the deck's folder`() {
        writeAcme("theirs", "other", "theirs")
        val mine = root.resolve("mine")
        mine.resolve("d.assets").createDirectories().resolve("Acme.ttf").writeText("mine")
        val own = DeckFontDeclaration(family = "Acme Old", src = "Acme.ttf")
        val store = store(deck().copy(fonts = listOf(own)))
        val controller = DocumentThemeInspectorController(store).apply { deckDir = { mine } }
        assertTrue(controller.copyThemesFromDocument(source("Acme", fonts = listOf(acme)), sourceDir = root.resolve("theirs")))
        assertEquals(listOf("mine", "theirs"), loadedFonts(store, mine))
    }

    @Test
    fun `a copied font does not fill in for a missing file of the deck`() {
        writeAcme("theirs", "other", "theirs")
        val mine = root.resolve("mine").createDirectories()
        val store = store(deck().copy(fonts = listOf(DeckFontDeclaration(family = "Acme Old", src = acme.src))))
        val controller = DocumentThemeInspectorController(store).apply { deckDir = { mine } }
        assertTrue(controller.copyThemesFromDocument(source("Acme", fonts = listOf(acme)), sourceDir = root.resolve("theirs")))
        assertEquals(listOf(null, "theirs"), loadedFonts(store, mine))
    }

    @Test
    fun `a font file named like a built-in one is copied with the theme`() {
        root.resolve("theirs/other.assets/fonts/acme").createDirectories().resolve("Inter-Bold.ttf").writeText("theirs")
        val mine = root.resolve("mine").createDirectories()
        val store = store(deck())
        val controller = DocumentThemeInspectorController(store).apply { deckDir = { mine } }
        val theirs = DeckFontDeclaration(family = "Acme", src = "fonts/acme/Inter-Bold.ttf")
        assertTrue(controller.copyThemesFromDocument(source("Acme", fonts = listOf(theirs)), sourceDir = root.resolve("theirs")))
        assertEquals(listOf("theirs"), loadedFonts(store, mine))
    }

    /** What each font of the deck in [dir] loads, in the order the deck declares them. */
    private fun loadedFonts(store: DeckDocumentStore, dir: Path): List<String?> =
        store.document.fonts.map { documentFontFile(store.document, dir.toString(), it.src!!)?.readText() }

    @Test
    fun `an embedded font that cannot be copied is named and not declared`() {
        writeAcme("theirs", "other", "acme")
        val store = store(deck().copy(fonts = BundledFontCatalog.Inter))
        // The deck has no folder to put the file in.
        val controller = DocumentThemeInspectorController(store)
        assertTrue(controller.copyThemesFromDocument(source("Acme", fonts = listOf(acme)), sourceDir = root.resolve("theirs")))
        assertEquals(BundledFontCatalog.Inter, store.document.fonts)
        assertTrue("could not be copied: Acme." in controller.lastCopyStatus.orEmpty(), controller.lastCopyStatus)
    }

    @Test
    fun `a font that cannot be added leaves nothing of its good fallback`() {
        writeAcme("theirs", "other", "acme")
        val mine = root.resolve("mine").createDirectories()
        val store = store(deck().copy(fonts = BundledFontCatalog.Inter))
        val controller = DocumentThemeInspectorController(store).apply { deckDir = { mine } }
        val oscine = DeckFontDeclaration(family = "Oscine", system = true, fallback = "Acme")
        val fonts = listOf(oscine, oscine.copy(weight = 700, fallback = "Gone"), acme)
        assertTrue(controller.copyThemesFromDocument(source("Oscine", fonts = fonts), sourceDir = root.resolve("theirs")))
        assertEquals(BundledFontCatalog.Inter, store.document.fonts)
        assertFalse(Files.exists(mine.resolve("d.assets/fonts/acme/Acme.ttf")))
    }

    @Test
    fun `a refused copy leaves no font files behind`() {
        writeAcme("theirs", "other", "acme")
        val mine = root.resolve("mine").createDirectories()
        val store = store(deck())
        val controller = DocumentThemeInspectorController(store).apply { deckDir = { mine } }
        val open = store.begin("Another edit")
        assertFalse(controller.copyThemesFromDocument(source("Acme", fonts = listOf(acme)), sourceDir = root.resolve("theirs")))
        open?.cancel()
        assertFalse(Files.exists(mine.resolve("d.assets/fonts/acme/Acme.ttf")))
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

    // --- Undo and Redo ------------------------------------------------------------------------------

    @Test
    fun `Undo and Redo name the theme when the deck has more than one`() {
        val store = store(deck(themes = mapOf("dark" to dark, "light" to light)))
        val controller = DocumentThemeInspectorController(store)
        controller.selectTheme("dark")
        assertTrue(controller.setThemeColor("accent", "#112233"))
        assertTrue(controller.setTypographyFamily("title", "Inter"))
        assertTrue(controller.beginGesture("Adjust typography codeCompact line height"))
        controller.updateTypographyRole("codeCompact", useActiveGesture = true) { it.copy(lineHeight = 2.0) }
        controller.commitGesture()
        controller.selectTheme("light")

        val gesture = HistoryActionNames.undoTitle(store.undoLabel)
        assertTrue(gesture.startsWith("Undo “dark”: adjust typography"), "a long name keeps the theme ($gesture)")
        store.undo()
        assertEquals("Undo “dark”: change typography title font", HistoryActionNames.undoTitle(store.undoLabel))
        store.undo()
        assertEquals("Undo “dark”: edit theme color accent", HistoryActionNames.undoTitle(store.undoLabel))
        store.undo()
        assertEquals("Redo “dark”: edit theme color accent", HistoryActionNames.redoTitle(store.redoLabel))
        assertEquals("light", controller.activeThemeName, "Undo does not switch the theme")
    }

    @Test
    fun `adding a font to a theme role names the theme when the deck has more than one`() {
        fun label(themes: Map<String, DeckThemeSpec>) =
            DocumentThemeInspectorController(store(deck(themes = themes))).fontSheetTarget("title").applyLabel?.invoke("Bitter")
        assertEquals("“dark”: add font “Bitter” to Title", label(mapOf("dark" to dark, "light" to light)))
        assertEquals("Add font “Bitter” to Title", label(mapOf("dark" to dark)))
    }
}
