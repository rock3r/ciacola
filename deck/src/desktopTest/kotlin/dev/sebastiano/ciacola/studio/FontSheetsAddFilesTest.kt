package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontFamily
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontDeckEdit
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsPickerSource
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsProgress
import dev.sebastiano.ciacola.core.fonts.google.PreparedGoogleFontFamilies
import dev.sebastiano.ciacola.core.fonts.google.PreparedGoogleFontFamily
import dev.sebastiano.ciacola.core.fonts.pairing.FontRole
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.design.FontSheetTarget
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * A family that the deck declares, but whose files are not there, gets them from the font sheets. A fake
 * source stands in for Google Fonts, so no test reaches the network.
 */
@OptIn(ExperimentalTestApi::class)
class FontSheetsAddFilesTest {

    /** Every family has one static file, as [face] declares it. */
    private class FakeGoogleFonts(private val offline: Boolean = false) : GoogleFontsPickerSource {
        val prepared = CopyOnWriteArrayList<String>()
        val discarded = CopyOnWriteArrayList<String>()
        val previewed = CopyOnWriteArrayList<String>()

        override fun search(text: String, declaredFamilies: List<String>, limit: Int): List<GoogleFontFamily> = emptyList()

        override fun isDownloaded(family: GoogleFontFamily) = false

        override fun isOffline() = offline

        override fun prepare(family: GoogleFontFamily, onProgress: (GoogleFontsProgress) -> Unit): PreparedGoogleFontFamily {
            prepared += family.family
            return object : PreparedGoogleFontFamily {
                override val family: String = family.family

                // As the real one: a document that already names these files does not change.
                override fun commit(store: DeckDocumentStore, label: String, then: (DeckDocument) -> DeckDocument): Boolean {
                    val edit = { document: DeckDocument -> then(GoogleFontDeckEdit.apply(document, mapOf(family.family to listOf(face(family.family))))) }
                    return edit(store.committedDocument) != store.committedDocument && store.edit(label, edit)
                }

                override fun discard() {
                    discarded += family.family
                }
            }
        }

        /** Records [family] and has no preview files for it. */
        override fun previewFaces(family: GoogleFontFamily, onProgress: (GoogleFontsProgress) -> Unit): List<DeckFontDeclaration> {
            previewed += family.family
            return emptyList()
        }

        override fun prepareFamilies(families: List<GoogleFontFamily>, onProgress: (GoogleFontsProgress) -> Unit): PreparedGoogleFontFamilies {
            prepared += families.map { it.family }
            return object : PreparedGoogleFontFamilies {
                override val declarations = families.associate { it.family to listOf(face(it.family)) }

                override fun discard() {
                    discarded += families.map { it.family }
                }
            }
        }
    }

    private fun deckWith(vararg faces: DeckFontDeclaration): DeckDocument =
        loadFoundationTestDocument().let { it.copy(fonts = it.fonts + faces) }

    private fun workspace(document: DeckDocument, source: GoogleFontsPickerSource): StudioWorkspaceController {
        val specimens = AllDocumentDecks.foundation.specimens
        val store = createLoadedTestDeckStore(document)
        return StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store, specimens = specimens).also { it.googleFonts = source },
            elementController = DocumentElementInspectorController(store = store, specimens = specimens),
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store, specimens = specimens),
        )
    }

    /** Opens Browse Google Fonts on [document], searches for Lobster and waits for its row to show [button]. */
    private fun ComposeUiTest.browseLobster(
        document: DeckDocument,
        source: GoogleFontsPickerSource,
        button: String,
        target: FontSheetTarget = FontSheetTarget(pairRole = null),
    ): StudioFontSheets {
        val sheets = workspace(document, source).fontSheets
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_000.dp, 700.dp)) { StudioFontSheetHost(sheets) }
            }
        }
        runOnIdle { sheets.browseGoogleFonts(target) }
        waitForIdle()
        onNodeWithTag(FontSheetTags.BROWSE_SEARCH, useUnmergedTree = true).performTextInput("lobster")
        val label = hasText(button) and hasAnyAncestor(hasTestTag(LOBSTER_ADD))
        waitUntil(timeoutMillis = 10_000) { onAllNodes(label, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        return sheets
    }

    @Test
    fun `Browse adds the files of a system font in one undo step`() = runComposeUiTest {
        val source = FakeGoogleFonts()
        val before = deckWith(DeckFontDeclaration(family = "Lobster", system = true, fallback = "Inter"))
        val sheets = browseLobster(before, source, "Add files")

        onNodeWithTag(LOBSTER_ADD, useUnmergedTree = true).performClick()
        waitUntil(timeoutMillis = 5_000) { !sheets.isOpen }

        assertEquals(listOf(face("Lobster")), sheets.store.document.fonts.filter { it.family == "Lobster" })
        runOnIdle { sheets.store.undo() }
        assertEquals(before, sheets.store.document)
    }

    @Test
    fun `the files, the deck's name of the font and the picker's font change together`() = runComposeUiTest {
        val source = FakeGoogleFonts()
        val missing = DeckFontDeclaration(family = "lobster", src = "fonts/gone/Lobster.ttf", weight = 400)
        val before = deckWith(missing)
        val target = FontSheetTarget(
            pairRole = null,
            applyLabel = { "Add font “$it” to the title" },
            apply = { document, family -> document.copy(title = "Uses $family") },
        )
        val sheets = browseLobster(before, source, "Add files", target)

        onNodeWithTag(LOBSTER_ADD, useUnmergedTree = true).performClick()
        waitUntil(timeoutMillis = 5_000) { !sheets.isOpen }

        assertEquals(listOf(face("Lobster")), sheets.store.document.fonts.filter { it.family.equals("lobster", ignoreCase = true) })
        assertEquals("Uses Lobster", sheets.store.document.title)
        runOnIdle { sheets.store.undo() }
        assertEquals(before, sheets.store.document)
    }

    @Test
    fun `files that come back under the same name stay in the deck folder`() = runComposeUiTest {
        val source = FakeGoogleFonts()
        val sheets = browseLobster(deckWith(face("Lobster")), source, "Add files")

        onNodeWithTag(LOBSTER_ADD, useUnmergedTree = true).performClick()
        waitUntil(timeoutMillis = 5_000) { !sheets.isOpen }

        assertEquals(listOf("Lobster"), source.prepared.toList())
        assertEquals(emptyList(), source.discarded.toList(), "the document names these files")
    }

    @Test
    fun `offline, Add files waits for the network as Add does`() = runComposeUiTest {
        val source = FakeGoogleFonts(offline = true)
        browseLobster(deckWith(DeckFontDeclaration(family = "Lobster", system = true, fallback = "Inter")), source, "Add files")
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag("${FontSheetTags.BROWSE_STATUS}-offline", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }

        onNodeWithTag(LOBSTER_ADD, useUnmergedTree = true).assertIsNotEnabled()
    }

    @Test
    fun `Use pairing gets the files of a declared family that it sets`() {
        val source = FakeGoogleFonts()
        val before = deckWith(DeckFontDeclaration(family = "Lobster", system = true, fallback = "Inter"))
        val sheets = workspace(before, source).fontSheets

        val used = runBlocking { sheets.usePairing(mapOf(FontRole.Display to "Lobster", FontRole.Body to "Inter")) {} }

        assertTrue(used)
        // Inter loads from the app, so it stays as it is.
        assertEquals(listOf("Lobster"), source.prepared.toList())
        assertEquals(before.fonts.filter { it.family == "Inter" }, sheets.store.document.fonts.filter { it.family == "Inter" })
        assertEquals(listOf(face("Lobster")), sheets.store.document.fonts.filter { it.family == "Lobster" })
        assertEquals("Lobster", sheets.store.document.themes.getValue(sheets.themeName).typography["title"]?.font)
        assertEquals("“${sheets.themeName}”: use font pairing", sheets.store.undoLabel, "the deck has two themes")
        sheets.store.undo()
        assertEquals(before, sheets.store.document)
    }

    @Test
    fun `the previews keep the files that load, as Use pairing does`() {
        val broken = DeckFontDeclaration(family = "Lobster", src = "fonts/gone/Lobster.ttf", weight = 400)
        // A file that the app has: it loads, and it has a weight that the new file lacks.
        val black = BundledFontCatalog.Inter.first { it.weight == 900 && !it.italic }.copy(family = "Lobster")
        val sheets = workspace(deckWith(broken, black), FakeGoogleFonts()).fontSheets

        val previewed = runBlocking { sheets.facesWithLoadingOnes(mapOf("Lobster" to listOf(face("Lobster"))), sheets.loadFontFiles()) }
        runBlocking { sheets.usePairing(mapOf(FontRole.Display to "Lobster", FontRole.Body to "Inter")) {} }

        assertEquals(listOf(face("Lobster"), black), previewed.getValue("Lobster"))
        assertEquals(previewed.getValue("Lobster"), sheets.store.document.fonts.filter { it.family == "Lobster" })
    }

    @Test
    fun `Pair Fonts fetches preview files for a family that the deck spells another way`() = runComposeUiTest {
        val source = FakeGoogleFonts()
        val missing = DeckFontDeclaration(family = "LobsterTwo", src = "fonts/gone/LobsterTwo.ttf", weight = 400)
        val sheets = workspace(deckWith(missing), source).fontSheets
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_000.dp, 700.dp)) { StudioFontSheetHost(sheets) }
            }
        }
        runOnIdle { sheets.pairFonts(FontSheetTarget(pairRole = null)) }
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag(FontSheetTags.PAIR_KIT + 0, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }

        onNodeWithTag(FontSheetTags.PAIR_FAMILY + "display", useUnmergedTree = true).performMouseInput { click() }
        waitForIdle()
        // The menu item merges its label, so the merged node carries the click.
        onNodeWithText("LobsterTwo").performSemanticsAction(SemanticsActions.OnClick)

        // Use pairing would add the files of this family, so the preview needs them too.
        waitUntil(timeoutMillis = 10_000) { "Lobster Two" in source.previewed }
    }

    private companion object {
        const val LOBSTER_ADD = FontSheetTags.BROWSE_ROW + "lobster-add"

        fun face(family: String) =
            DeckFontDeclaration(family = family, src = "fonts/${family.lowercase()}/$family-Regular.ttf", weight = 400)
    }
}
