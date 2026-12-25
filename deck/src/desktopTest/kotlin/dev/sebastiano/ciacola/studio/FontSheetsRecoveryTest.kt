package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontFamily
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsException
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsPickerSource
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsProgress
import dev.sebastiano.ciacola.core.fonts.google.PreparedGoogleFontFamily
import dev.sebastiano.ciacola.core.fonts.sheets.BrowseFonts
import dev.sebastiano.ciacola.core.fonts.sheets.BrowseFontsFilter
import dev.sebastiano.ciacola.core.fonts.sheets.BrowseFontsRow
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.design.FontSheetTarget
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The font sheets after something went wrong: Try again adds the family that failed, and a sheet
 * opened offline works again when the network comes back. The search and the arrow keys also keep the
 * row they reach while the pointer rests on the list. A fake source stands in for Google Fonts, so no test
 * reaches the network.
 */
@OptIn(ExperimentalTestApi::class)
class FontSheetsRecoveryTest {

    /** Every download fails; the fake records which families were asked for. */
    private class FailingGoogleFonts : GoogleFontsPickerSource {
        @Volatile var offline = false
        @Volatile var lastPreviewNanos = 0L
        val prepared = CopyOnWriteArrayList<String>()
        val offlinePreviews = CopyOnWriteArrayList<String>()
        val onlinePreviews = CopyOnWriteArrayList<String>()

        override fun search(text: String, declaredFamilies: List<String>, limit: Int): List<GoogleFontFamily> = emptyList()

        override fun isDownloaded(family: GoogleFontFamily) = false

        override fun isOffline() = offline

        override fun prepare(family: GoogleFontFamily, onProgress: (GoogleFontsProgress) -> Unit): PreparedGoogleFontFamily {
            prepared += family.family
            throw GoogleFontsException(GoogleFontsException.Reason.Network, "The download failed.")
        }

        override fun previewFaces(family: GoogleFontFamily, onProgress: (GoogleFontsProgress) -> Unit): List<DeckFontDeclaration> {
            lastPreviewNanos = System.nanoTime()
            (if (offline) offlinePreviews else onlinePreviews) += family.family
            throw GoogleFontsException(GoogleFontsException.Reason.Network, "The download failed.")
        }
    }

    private val specimens = AllDocumentDecks.foundation.specimens

    private fun workspace(source: GoogleFontsPickerSource): StudioWorkspaceController {
        val store = createLoadedTestDeckStore()
        return StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store, specimens = specimens).also { it.googleFonts = source },
            elementController = DocumentElementInspectorController(store = store, specimens = specimens),
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store, specimens = specimens),
        )
    }

    private fun ComposeUiTest.show(
        source: GoogleFontsPickerSource,
        workspace: StudioWorkspaceController = workspace(source),
        open: StudioFontSheets.() -> Unit,
    ): StudioFontSheets {
        val sheets = workspace.fontSheets
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_000.dp, 700.dp)) { StudioFontSheetHost(sheets) }
            }
        }
        runOnIdle { sheets.open() }
        waitForIdle()
        return sheets
    }

    private fun ComposeUiTest.isShown(tag: String): Boolean =
        onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.waitForTag(tag: String) = waitUntil(timeoutMillis = 10_000) { isShown(tag) }

    private fun rowsOf(sheets: StudioFontSheets, text: String = ""): List<BrowseFontsRow> = BrowseFonts.search(
        sheets.pairing.catalog,
        BrowseFontsFilter(text),
        DeckFontFamilyChoices.declaredFamilies(sheets.store.document.fonts),
    )

    private fun rowTag(row: BrowseFontsRow) = FontSheetTags.BROWSE_ROW + row.family.slug

    private fun ComposeUiTest.pointAt(row: BrowseFontsRow) {
        onNodeWithTag(rowTag(row), useUnmergedTree = true).performMouseInput { moveTo(center) }
        waitForIdle()
    }

    @Test
    fun `Try again adds the family that failed, not the row the pointer crossed since`() = runComposeUiTest {
        val source = FailingGoogleFonts()
        val sheets = show(source) { browseGoogleFonts(FontSheetTarget(pairRole = null)) }
        val rows = rowsOf(sheets)
        waitForTag(rowTag(rows.first()))
        val (failing, other) = rows.filter { !it.inDeck && bundledFaces(it.family.family).isEmpty() && isShown(rowTag(it)) }.take(2)

        pointAt(failing)
        onNodeWithTag("${rowTag(failing)}-add", useUnmergedTree = true).performClick()
        waitForTag("${FontSheetTags.BROWSE_STATUS}-failed")
        pointAt(other)
        onNodeWithTag(rowTag(other), useUnmergedTree = true).assertIsSelected()
        onNodeWithText("Try again").performClick()
        waitUntil(timeoutMillis = 5_000) { source.prepared.size == 2 }

        assertEquals(listOf(failing.family.family, failing.family.family), source.prepared.toList())
    }

    @Test
    fun `Enter right after typing does not add a family of the search before`() = runComposeUiTest {
        val source = FailingGoogleFonts()
        val sheets = show(source) { browseGoogleFonts(FontSheetTarget(pairRole = null)) }
        val rows = rowsOf(sheets)
        waitForTag(rowTag(rows.first()))
        val match = rowsOf(sheets, "lobster").first()
        val before = rows.first { !it.inDeck && bundledFaces(it.family.family).isEmpty() && isShown(rowTag(it)) && it != match }
        pointAt(before)

        val search = onNodeWithTag(FontSheetTags.BROWSE_SEARCH, useUnmergedTree = true)
        // No frame passes between the two, so the list still shows the rows of the empty search.
        mainClock.autoAdvance = false
        search.performTextInput("lobster")
        search.performKeyInput { pressKey(Key.Enter) }
        mainClock.autoAdvance = true
        waitUntil(timeoutMillis = 10_000) { isShown(rowTag(match)) && !isShown(rowTag(before)) }
        search.performKeyInput { pressKey(Key.Enter) }
        waitUntil(timeoutMillis = 5_000) { source.prepared.isNotEmpty() }
        waitForTag("${FontSheetTags.BROWSE_STATUS}-failed")

        assertEquals(listOf(match.family.family), source.prepared.toList())
    }

    @Test
    fun `a family that downloads while the deck changes is not added to the new deck`() = runComposeUiTest {
        val gate = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val source = object : GoogleFontsPickerSource by FailingGoogleFonts() {
            override fun prepare(family: GoogleFontFamily, onProgress: (GoogleFontsProgress) -> Unit): PreparedGoogleFontFamily {
                // Like a copy that is past its last blocking call, the wait ignores the interrupt of a closed sheet.
                while (true) {
                    try {
                        gate.await(10, TimeUnit.SECONDS)
                        break
                    } catch (_: InterruptedException) {
                    }
                }
                return object : PreparedGoogleFontFamily {
                    override val family: String = family.family

                    override fun commit(store: DeckDocumentStore, label: String, then: (DeckDocument) -> DeckDocument): Boolean =
                        store.edit(label) { then(it.copy(fonts = it.fonts + DeckFontDeclaration(family = family.family, src = "fonts/new.ttf"))) }
                            .also { finished.countDown() }

                    override fun discard() = finished.countDown()
                }
            }
        }
        val workspace = workspace(source)
        val sheets = show(source, workspace) { browseGoogleFonts(FontSheetTarget(pairRole = null)) }
        val rows = rowsOf(sheets)
        waitForTag(rowTag(rows.first()))
        val row = rows.first { !it.inDeck && bundledFaces(it.family.family).isEmpty() && isShown(rowTag(it)) }
        pointAt(row)
        onNodeWithTag("${rowTag(row)}-add", useUnmergedTree = true).performClick()
        waitForIdle()

        fun showDeckOf(other: StudioWorkspaceController) = runOnIdle {
            workspace.swapControllers(
                other.store, other.timelineController, other.elementController, other.themeController, other.lintController,
                other.syncController, other.keyboardController,
            )
        }
        // The same deck, read again from its file, keeps the sheet.
        val opened = workspace.store
        val reloaded = opened.document.copy(title = "Reloaded")
        runOnIdle { opened.applyExternalChange(reloaded) }
        showDeckOf(workspace)
        waitForIdle()
        assertTrue(sheets.isOpen, "A reload closed the sheet")

        val next = workspace(source)
        val untouched = next.store.document
        showDeckOf(next)
        waitForIdle()
        assertFalse(sheets.isOpen, "The sheet of the deck before is still open")
        gate.countDown()
        waitUntil(timeoutMillis = 5_000) { finished.count == 0L }
        waitForIdle()

        assertEquals(untouched, next.store.document)
        assertEquals(reloaded, opened.document)
    }

    /** Lets the frames pass in which Compose tells the new content about the pointer at rest over it. */
    private fun ComposeUiTest.settle() = repeat(5) {
        mainClock.advanceTimeByFrame()
        waitForIdle()
    }

    @Test
    fun `the first match stays active under a pointer at rest`() = runComposeUiTest {
        val sheets = show(FailingGoogleFonts()) { browseGoogleFonts(FontSheetTarget(pairRole = null)) }
        val rows = rowsOf(sheets)
        waitForTag(rowTag(rows.first()))
        val matches = rowsOf(sheets, "ro")
        assertTrue(matches.size > 5, "The pointer needs a match under it")
        val gone = rows.first { row -> isShown(rowTag(row)) && matches.none { it.family.slug == row.family.slug } }
        pointAt(rows[3])
        onNodeWithTag(rowTag(rows[3]), useUnmergedTree = true).assertIsSelected()

        onNodeWithTag(FontSheetTags.BROWSE_SEARCH, useUnmergedTree = true).performTextInput("ro")
        waitUntil(timeoutMillis = 10_000) { !isShown(rowTag(gone)) }
        settle()

        onNodeWithTag(rowTag(matches.first()), useUnmergedTree = true).assertIsSelected()
    }

    @Test
    fun `the arrow keys keep their row when the list scrolls under a pointer at rest`() = runComposeUiTest {
        val sheets = show(FailingGoogleFonts()) { browseGoogleFonts(FontSheetTarget(pairRole = null)) }
        val rows = rowsOf(sheets)
        waitForTag(rowTag(rows.first()))
        pointAt(rows[3])

        repeat(8) {
            onNodeWithTag(FontSheetTags.BROWSE_SEARCH, useUnmergedTree = true).performKeyInput { pressKey(Key.DirectionDown) }
            settle()
        }

        onNodeWithTag(rowTag(rows[11]), useUnmergedTree = true).assertIsSelected()
    }

    @Test
    fun `clearing the Browse search with a click gives the keyboard back to the field`() = runComposeUiTest {
        show(FailingGoogleFonts()) { browseGoogleFonts(FontSheetTarget(pairRole = null)) }
        onNodeWithTag(FontSheetTags.BROWSE_SEARCH, useUnmergedTree = true).performTextInput("zzzz")
        waitForIdle()
        onNodeWithTag("Jewel.Search.Clear", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag(FontSheetTags.BROWSE_SEARCH, useUnmergedTree = true).assertIsFocused()
    }

    @Test
    fun `Browse Google Fonts drops its offline note when the network comes back`() = runComposeUiTest {
        val source = FailingGoogleFonts().apply { offline = true }
        show(source) { browseGoogleFonts(FontSheetTarget(pairRole = null)) }
        waitForTag("${FontSheetTags.BROWSE_STATUS}-offline")

        source.offline = false
        // The sheet looks every two seconds of the test clock, which runs with the wait.
        waitUntil(timeoutMillis = 10_000) { !isShown("${FontSheetTags.BROWSE_STATUS}-offline") }
    }

    @Test
    fun `offline, only a family that does not come with Ciacola needs a download`() = runComposeUiTest {
        val source = FailingGoogleFonts().apply { offline = true }
        val sheets = show(source) { browseGoogleFonts(FontSheetTarget(pairRole = null)) }
        waitForTag("${FontSheetTags.BROWSE_STATUS}-offline")
        val bundled = listOf("Inter", "Roboto", "Montserrat", "Fredoka").map { name -> rowsOf(sheets, name).first { it.family.family == name } }.first { !it.inDeck }
        val other = rowsOf(sheets, "lobster").first()
        val search = onNodeWithTag(FontSheetTags.BROWSE_SEARCH, useUnmergedTree = true)
        for ((row, needsDownload) in listOf(bundled to false, other to true)) {
            search.performTextReplacement(row.family.family)
            waitForTag(rowTag(row))
            waitForTag("${rowTag(row)}-add")
            val note = hasText("Needs a download") and hasAnyAncestor(hasTestTag(rowTag(row)))
            assertEquals(if (needsDownload) 1 else 0, onAllNodes(note, useUnmergedTree = true).fetchSemanticsNodes().size, row.family.family)
        }
    }

    @Test
    fun `Pair Fonts fetches its previews again when the network comes back`() = runComposeUiTest {
        val source = FailingGoogleFonts().apply { offline = true }
        show(source) { pairFonts(FontSheetTarget(pairRole = null)) }
        waitForTag("${FontSheetTags.PAIR_STATUS}-offline")
        // Every preview was tried offline, and nothing more is on its way.
        waitUntil(timeoutMillis = 30_000) {
            source.offlinePreviews.isNotEmpty() && System.nanoTime() - source.lastPreviewNanos > SETTLED_NANOS
        }

        source.offline = false
        waitUntil(timeoutMillis = 10_000) { source.onlinePreviews.isNotEmpty() }
        waitUntil(timeoutMillis = 10_000) { !isShown("${FontSheetTags.PAIR_STATUS}-offline") }
    }

    private companion object {
        const val SETTLED_NANOS = 1_000_000_000L
    }
}
