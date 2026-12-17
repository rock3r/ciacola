package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.google.DeckGoogleFontsPickerSource
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontPreviewSubsetSource
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontPreviews
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsPickerSource
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsTransport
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
 * Opening a font sheet prepares the downloads that the sheet needs: once, and off the UI thread.
 * Browse Google Fonts warms up the preview downloads, as the Font cycle popup does. Pair Fonts
 * warms up the font cache's downloads, which fetch its candidate families. The real picker source
 * runs over fake transports, so no test reaches the network.
 */
@OptIn(ExperimentalTestApi::class)
class FontSheetsWarmUpTest {

    /** An offline transport that records the thread of each warm-up. */
    private class RecordingTransport : GoogleFontsTransport {
        val warmUpThreads: MutableList<Thread> = Collections.synchronizedList(mutableListOf())

        override fun get(url: String, maxBytes: Long): ByteArray = throw java.io.IOException("offline")

        override fun warmUp() {
            warmUpThreads += Thread.currentThread()
        }
    }

    /**
     * The real picker source with [cacheTransport] under its font cache, and previews over
     * [previewsTransport], so a test can tell which of the two a sheet warmed up.
     */
    private class Transports {
        val cacheTransport = RecordingTransport()
        val previewsTransport = RecordingTransport()
        private val deck = DeckGoogleFontsPickerSource(
            location = { null },
            transport = cacheTransport,
            cacheDir = Files.createTempDirectory("font-sheets-warm-up-cache"),
        )
        val source: GoogleFontsPickerSource = object : GoogleFontsPickerSource by deck {
            override val previews = GoogleFontPreviews(
                GoogleFontPreviewSubsetSource(previewsTransport),
                Files.createTempDirectory("font-sheets-warm-up-previews"),
            )
        }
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

    /**
     * Opens a sheet with [open] twice, closing it in between. Checks that [warmed] picks the
     * transport that warmed up once, off the UI thread, and that the other transport did not.
     */
    private fun ComposeUiTest.assertOpeningTwiceWarmsUpOnce(
        warmed: (Transports) -> RecordingTransport,
        open: StudioFontSheets.() -> Unit,
    ) {
        val transports = Transports()
        val ws = workspace(transports.source)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_000.dp, 700.dp)) { StudioFontSheetHost(ws.fontSheets) }
            }
        }
        val uiThread = runOnUiThread { Thread.currentThread() }
        val expected = warmed(transports)
        val other = if (expected === transports.cacheTransport) transports.previewsTransport else transports.cacheTransport

        runOnIdle { ws.fontSheets.open() }
        waitUntil(timeoutMillis = 5_000) { expected.warmUpThreads.isNotEmpty() }
        runOnIdle { ws.fontSheets.close() }
        waitForIdle()
        runOnIdle { ws.fontSheets.open() }
        waitForIdle()

        assertEquals(1, expected.warmUpThreads.size, "The warm-up runs once for a source.")
        assertTrue(expected.warmUpThreads.single() !== uiThread, "The warm-up ran on the UI thread.")
        assertTrue(other.warmUpThreads.isEmpty(), "The sheet warmed up a transport it does not use.")
    }

    @Test
    fun `opening Browse Google Fonts warms up the preview downloads once, off the UI thread`() = runComposeUiTest {
        assertOpeningTwiceWarmsUpOnce({ it.previewsTransport }) { browseGoogleFonts(FontSheetTarget(pairRole = null)) }
    }

    @Test
    fun `opening Pair Fonts warms up the font cache downloads once, off the UI thread`() = runComposeUiTest {
        assertOpeningTwiceWarmsUpOnce({ it.cacheTransport }) { pairFonts(FontSheetTarget(pairRole = null)) }
    }
}
