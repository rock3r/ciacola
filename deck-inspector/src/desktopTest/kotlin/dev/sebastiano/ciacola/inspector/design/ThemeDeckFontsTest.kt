package dev.sebastiano.ciacola.inspector.design

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.inspector.element.setKeymapContent
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Deck Theme (F7) → Type (#34): the Font picker offers built-in families and declares the one
 * picked in the same undo step, and the Deck fonts list shows each declared family with its details
 * and license, and a Remove action that is off, with a warning that says where, while the deck
 * still uses the family.
 */
@OptIn(ExperimentalTestApi::class)
class ThemeDeckFontsTest {

    private fun store(fonts: List<DeckFontDeclaration>, typography: Map<String, TextStyleOverride> = emptyMap()) =
        DeckDocumentStore(
            DeckDocument(
                id = "theme-fonts",
                title = "Theme fonts",
                defaultTheme = "dark",
                themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", typography = typography)),
                fonts = fonts,
                slides = listOf(SlideSpec(id = "s1")),
            ),
            initialLoad = DeckLoadState.Loaded,
        )

    private fun ComposeUiTest.showTypeTab(controller: DocumentThemeInspectorController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(440.dp, 2400.dp)) { DocumentThemeInspectorUi(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-theme-tab-typography", useUnmergedTree = true).performClick()
        waitForIdle()
    }

    private fun ComposeUiTest.item(tag: String) = onNode(hasClickAction() and hasAnyDescendant(hasTestTag(tag)), useUnmergedTree = true)

    private fun ComposeUiTest.has(tag: String) = onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun pickingABuiltInFamilyDeclaresItInTheSameUndoStep() = runComposeUiTest {
        val store = store(BundledFontCatalog.Inter)
        val controller = DocumentThemeInspectorController(store).apply { selectedTypographyRole = "heading" }
        showTypeTab(controller)
        onNodeWithTag("ciacola-doc-theme-typo-family", useUnmergedTree = true).performMouseInput { click() }
        waitForIdle()
        assertTrue(has("ciacola-doc-theme-typo-family-item-deck-Inter"))
        assertFalse(has("ciacola-doc-theme-typo-family-item-builtin-Inter"))
        item("ciacola-doc-theme-typo-family-item-builtin-Roboto").performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()

        assertEquals("Roboto", store.document.themes.getValue("dark").typography.getValue("heading").font)
        assertTrue(BundledFontCatalog.Roboto in store.document.fonts)
        onNodeWithTag("ciacola-doc-theme-typo-family-label", useUnmergedTree = true).assertTextContains("Roboto")
        assertTrue(has("ciacola-doc-theme-deck-font-Roboto"), "the new family joins the Deck fonts list")

        store.undo()
        waitForIdle()
        assertNull(store.document.themes.getValue("dark").typography["heading"]?.font)
        assertEquals(BundledFontCatalog.Inter, store.document.fonts)
        assertFalse(store.canUndo, "one undo step")
        assertFalse(has("ciacola-doc-theme-deck-font-Roboto"))

        store.redo()
        waitForIdle()
        assertEquals("Roboto", store.document.themes.getValue("dark").typography.getValue("heading").font)
        assertTrue(BundledFontCatalog.Roboto in store.document.fonts)
    }

    @Test
    fun deckFontsListShowsDetailsAndRemovesOnlyUnusedFamilies() = runComposeUiTest {
        val store = store(
            fonts = BundledFontCatalog.Inter + BundledFontCatalog.Fredoka,
            typography = mapOf("title" to TextStyleOverride(font = "Inter")),
        )
        val controller = DocumentThemeInspectorController(store).apply {
            fontAxisCatalog = dev.sebastiano.ciacola.core.fonts.FontAxisCatalog { family, _ ->
                if (family == "Fredoka") listOf(dev.sebastiano.ciacola.core.fonts.VariationAxisRange("wght", 300f, 400f, 700f)) else emptyList()
            }
            deckFontFaces = object : DeckFontFaces {
                override fun fontFamily(family: String) = null

                override fun files(family: String): List<Path> =
                    if (family == "Fredoka") listOf(Path.of("/decks/talk.assets/fonts/fredoka/Fredoka.ttf")) else emptyList()

                override fun license(family: String) = if (family == "Fredoka") DeckFontLicense.Ofl else null
            }
        }
        showTypeTab(controller)
        assertTrue(has("ciacola-doc-theme-deck-font-Inter"))
        assertTrue(has("ciacola-doc-theme-deck-font-Fredoka"))

        // Inter: built in, static, and still named by the title role, so it cannot be removed.
        onNodeWithTag("ciacola-doc-theme-deck-font-Inter-info", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-doc-theme-deck-font-Inter-axes", useUnmergedTree = true).assertTextContains("Static font")
        onNodeWithTag("ciacola-doc-theme-deck-font-Inter-source", useUnmergedTree = true).assertTextContains("Built into Ciacola")
        val removeInter = item("ciacola-doc-theme-deck-font-Inter-remove").fetchSemanticsNode()
        assertTrue(removeInter.config.getOrNull(SemanticsProperties.Disabled) != null, "an in-use family cannot be removed")
        onNodeWithTag("ciacola-doc-theme-deck-font-Inter-in-use", useUnmergedTree = true)
            .assertTextContains("Used by the Title role. Pick another font there to remove this one.")
        assertFalse(has("ciacola-doc-theme-deck-font-Inter-license"), "no license line when Ciacola cannot tell")
        onNodeWithTag("ciacola-doc-theme-deck-font-Inter-info", useUnmergedTree = true).performClick()
        waitForIdle()

        // Fredoka: embedded in the deck's assets, variable, and unused.
        onNodeWithTag("ciacola-doc-theme-deck-font-Fredoka-info", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-doc-theme-deck-font-Fredoka-axes", useUnmergedTree = true).assertTextContains("Weight 300–700")
        onNodeWithTag("ciacola-doc-theme-deck-font-Fredoka-source", useUnmergedTree = true).assertTextContains("Fredoka.ttf")
        waitUntil(timeoutMillis = 5_000) { has("ciacola-doc-theme-deck-font-Fredoka-license") }
        onNodeWithTag("ciacola-doc-theme-deck-font-Fredoka-license", useUnmergedTree = true).assertTextContains("SIL Open Font License 1.1")
        assertFalse(has("ciacola-doc-theme-deck-font-Fredoka-in-use"), "an unused family shows no warning")
        item("ciacola-doc-theme-deck-font-Fredoka-remove").performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        assertEquals(BundledFontCatalog.Inter, store.document.fonts)
        assertFalse(has("ciacola-doc-theme-deck-font-Fredoka"))

        store.undo()
        waitForIdle()
        assertEquals(BundledFontCatalog.Inter + BundledFontCatalog.Fredoka, store.document.fonts)
        assertTrue(has("ciacola-doc-theme-deck-font-Fredoka"))
    }

    @Test
    fun aFontFileIsShownInItsFolderOnlyWhenTheAuthorCanWorkWithItThere() = runComposeUiTest {
        var revealed by mutableStateOf(true)
        val store = store(listOf(DeckFontDeclaration(family = "Brand", src = "fonts/Brand.ttf")))
        showTypeTab(
            DocumentThemeInspectorController(store).apply {
                deckFontFaces = object : DeckFontFaces {
                    override fun fontFamily(family: String) = null

                    override fun files(family: String) = listOf(Path.of("/decks/talk.assets/fonts/Brand.ttf"))

                    override val canRevealFiles get() = revealed
                }
            },
        )
        val tag = "ciacola-doc-theme-deck-font-Brand"
        onNodeWithTag("$tag-info", useUnmergedTree = true).performClick()
        waitForIdle()
        assertTrue(has("$tag-reveal"), "a deck file")
        onNodeWithTag("$tag-info", useUnmergedTree = true).performClick()
        waitForIdle()

        revealed = false
        onNodeWithTag("$tag-info", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("$tag-source", useUnmergedTree = true).assertTextContains("Brand.ttf")
        assertTrue(has("$tag-remove"))
        assertFalse(has("$tag-reveal"), "a document")
    }

    @Test
    fun deckFontsThatDoNotLoadSaySo() = runComposeUiTest {
        val system = DeckFontDeclaration(family = "Ciacola No Such Font", system = true, fallback = "Inter")
        val file = DeckFontDeclaration(family = "Lost", src = "fonts/lost/Lost.ttf")
        val store = store(BundledFontCatalog.Inter + system + file)
        val controller = DocumentThemeInspectorController(store).apply { deckFontFaces = documentDeckFontFaces({ store.document }, { null }) }
        showTypeTab(controller)
        val expected = mapOf(
            "Ciacola No Such Font" to "Not found on this computer. Text uses Inter.",
            "Lost" to "Font file not found. Text uses the default font.",
            "Inter" to "Built into Ciacola",
        )
        for ((family, source) in expected) {
            val tag = "ciacola-doc-theme-deck-font-$family"
            onNodeWithTag("$tag-info", useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag("$tag-source", useUnmergedTree = true).assertTextContains(source)
            assertEquals(family == "Inter", has("$tag-axes"), "axes of $family")
            onNodeWithTag("$tag-info", useUnmergedTree = true).performClick()
            waitForIdle()
        }
    }

    @Test
    fun aDeckFontThatGetsOtherFilesIsDrawnInItsNewFace() = runComposeUiTest {
        // The fonts that come with the app are files here, so the deck loads them as its own.
        val fontsDir = generateSequence(Path.of("").toAbsolutePath()) { it.parent }
            .map { it.resolve("deck/src/desktopMain/resources") }
            .first { Files.isDirectory(it) }
        fun brand(file: String) = DeckFontDeclaration(family = "Brand", src = "fonts/$file")
        val store = store(listOf(brand("Inter-Regular.ttf")))
        val faces = documentDeckFontFaces({ store.document }, { fontsDir })
        showTypeTab(DocumentThemeInspectorController(store).apply { deckFontFaces = faces })
        fun drawnFace(): FontFamily? {
            val layouts = mutableListOf<TextLayoutResult>()
            onNodeWithTag("ciacola-doc-theme-deck-font-Brand-name", useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            return layouts.single().layoutInput.style.fontFamily
        }
        val before = assertNotNull(faces.fontFamily("Brand"))
        assertEquals(before, drawnFace())

        // The deck file changes while the list is open.
        store.applyExternalChange(store.document.copy(fonts = listOf(brand("JetBrainsMono-Regular.ttf"))))
        waitForIdle()
        val after = assertNotNull(faces.fontFamily("Brand"))
        assertNotEquals(before, after)
        assertEquals(after, drawnFace(), "the row draws the face of the new file")
    }
}
