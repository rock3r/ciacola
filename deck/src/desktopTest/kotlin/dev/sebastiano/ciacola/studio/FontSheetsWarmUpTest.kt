package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontFamily
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalogResource
import dev.sebastiano.ciacola.core.fonts.google.DeckGoogleFontsPickerSource
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontPreviewSubsetSource
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontPreviews
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsException
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsPickerSource
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsProgress
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsTransport
import dev.sebastiano.ciacola.core.fonts.google.PreparedGoogleFontFamily
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.design.FontSheetTarget
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.nio.file.Files
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Opening the Browse Google Fonts or the Pair Fonts sheet prepares the Google Fonts preview
 * downloads, as the Font cycle popup does: once for a previews store, and off the UI thread. A fake
 * source stands in for the network, so no test downloads anything.
 */
@OptIn(ExperimentalTestApi::class)
class FontSheetsWarmUpTest {

    /** The offline catalog, with previews whose transport records the thread of each warm-up and is offline. */
    private class WarmUpRecordingSource : GoogleFontsPickerSource {
        val warmUpThreads: MutableList<Thread> = Collections.synchronizedList(mutableListOf())

        private val transport = object : GoogleFontsTransport {
            override fun get(url: String, maxBytes: Long): ByteArray = throw java.io.IOException("offline")

            override fun warmUp() {
                warmUpThreads += Thread.currentThread()
            }
        }

        override val previews = GoogleFontPreviews(GoogleFontPreviewSubsetSource(transport), Files.createTempDirectory("font-sheets-warm-up"))

        override fun search(text: String, declaredFamilies: List<String>, limit: Int) =
            DeckGoogleFontsPickerSource.searchCatalog(GoogleFontsCatalogResource.catalog, text, declaredFamilies, limit)

        override fun isDownloaded(family: GoogleFontFamily) = false

        override fun isOffline() = false

        override fun prepare(family: GoogleFontFamily, onProgress: (GoogleFontsProgress) -> Unit): PreparedGoogleFontFamily =
            throw GoogleFontsException(GoogleFontsException.Reason.Rejected, "No downloads in this test.")
    }

    private fun workspace(source: GoogleFontsPickerSource): StudioWorkspaceController {
        val store = createLoadedTestDeckStore()
        val specimens = AllDocumentDecks.foundation.specimens
        return StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store, specimens = specimens).also { it.googleFonts = source },
            elementController = DocumentElementInspectorController(store = store, specimens = specimens),
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store, specimens = specimens),
        )
    }

    /** Opens a sheet with [open] twice, closing it in between, and checks that the previews warmed up once, off the UI thread. */
    private fun ComposeUiTest.assertOpeningTwiceWarmsUpOnce(open: StudioFontSheets.() -> Unit) {
        val source = WarmUpRecordingSource()
        val ws = workspace(source)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_000.dp, 700.dp)) { StudioFontSheetHost(ws.fontSheets) }
            }
        }
        val uiThread = runOnUiThread { Thread.currentThread() }

        runOnIdle { ws.fontSheets.open() }
        waitUntil(timeoutMillis = 5_000) { source.warmUpThreads.isNotEmpty() }
        runOnIdle { ws.fontSheets.close() }
        waitForIdle()
        runOnIdle { ws.fontSheets.open() }
        waitForIdle()

        assertEquals(1, source.warmUpThreads.size, "The warm-up runs once for a previews store.")
        assertTrue(source.warmUpThreads.single() !== uiThread, "The warm-up ran on the UI thread.")
    }

    @Test
    fun `opening Browse Google Fonts warms up the preview downloads once, off the UI thread`() = runComposeUiTest {
        assertOpeningTwiceWarmsUpOnce { browseGoogleFonts(FontSheetTarget(pairRole = null)) }
    }

    @Test
    fun `opening Pair Fonts warms up the preview downloads once, off the UI thread`() = runComposeUiTest {
        assertOpeningTwiceWarmsUpOnce { pairFonts(FontSheetTarget(pairRole = null)) }
    }
}
