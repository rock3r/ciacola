package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.WireStudioFontAxisCatalog
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The Deck fonts list does not lead the author to the files that Studio unpacked from a `.ciacola` document. */
@OptIn(ExperimentalTestApi::class)
class DocumentFontFilesTest {
    @Test
    fun onlyADeckFileShowsItsFontFilesInTheirFolder() = runComposeUiTest {
        val store = DeckDocumentStore(DeckDocument(id = "talk", slides = listOf(SlideSpec(id = "s1"))), initialLoad = DeckLoadState.Loaded)
        val element = DocumentElementInspectorController(store)
        val themes = DocumentThemeInspectorController(store)
        val timeline = DocumentTimelineController(store)
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = timeline,
            elementController = element,
            themeController = themes,
            lintController = DocumentDeckLintController(store),
        )
        var source by mutableStateOf(DeckSource.File(Path.of("talk.deck.json"), assetsDir = null))
        setContent { WireStudioFontAxisCatalog(store, source, element, themes, timeline, workspace.fontSheets, assetsRootDir = null) }
        waitForIdle()
        assertTrue(themes.deckFontFaces.canRevealFiles)

        // Save As turns the open deck into a document.
        source = DeckSource.File(Path.of("working-copy/deck/talk.deck.json"), assetsDir = null, document = Path.of("Talk.ciacola"))
        waitForIdle()
        assertFalse(themes.deckFontFaces.canRevealFiles)
    }
}
