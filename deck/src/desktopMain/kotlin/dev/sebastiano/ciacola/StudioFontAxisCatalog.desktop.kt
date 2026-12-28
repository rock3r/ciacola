package dev.sebastiano.ciacola

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import dev.sebastiano.ciacola.core.fonts.google.DeckGoogleFontsPickerSource
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.decks.googleFontsLocation
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.render.rememberDocumentTextBaselineMeasurer
import dev.sebastiano.ciacola.document.render.rememberDocumentTextHeightMeasurer
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.design.documentDeckFontFaces
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.documentDrawnFontWeights
import dev.sebastiano.ciacola.inspector.element.documentFontAxisCatalog
import dev.sebastiano.ciacola.studio.StudioFontSheets
import dev.sebastiano.ciacola.studio.resolveDeckFontsDir
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import java.nio.file.Path

/**
 * Gives the Design, Theme and Animate inspectors one font axis catalog backed by the renderer's
 * shared font resolver, so their axis sliders only offer the axes the selected face declares, and
 * gives the element inspector the stage's text measurer, so a text edit grows its frame to fit, and
 * the weights that the fonts draw, so Bold follows them.
 * The Theme dialog's Deck fonts list gets the same resolver, to draw each family in its own face.
 * The Animate inspector's Font cycle pickers get the Google Fonts catalog, embedding into the
 * deck's folder; it is set once per deck, so a test can replace it with a fake.
 */
@Composable
internal fun WireStudioFontAxisCatalog(
    store: DeckDocumentStore,
    deckSource: DeckSource,
    element: DocumentElementInspectorController,
    theme: DocumentThemeInspectorController,
    timeline: DocumentTimelineController,
    fontSheets: StudioFontSheets,
    assetsRootDir: String?,
) {
    val deckFile by rememberUpdatedState(deckSource as? DeckSource.File)
    val deckDir by rememberUpdatedState((deckSource as? DeckSource.File)?.file?.toAbsolutePath()?.normalize()?.parent)
    val fontsDir by rememberUpdatedState(resolveDeckFontsDir(deckSource))
    val fontsPath = remember(store) { { fontsDir?.let { Path.of(it) } } }
    val catalog = remember(store) { documentFontAxisCatalog({ store.document }, fontsPath) }
    element.fontAxisCatalog = catalog
    element.drawnFontWeights = remember(store) { documentDrawnFontWeights({ store.document }, fontsPath) }
    theme.fontAxisCatalog = catalog
    theme.deckFontFaces = remember(store) { documentDeckFontFaces({ store.document }, fontsPath, inDocument = { deckFile?.document != null }) }
    // Copy themes from another deck puts the themes' font files next to this deck.
    theme.deckDir = remember(store) { { deckDir } }
    theme.assetsDir = remember(store) { { deckFile?.assetsDir } }
    timeline.fontAxisCatalog = catalog
    remember(store, timeline) {
        timeline.googleFonts = DeckGoogleFontsPickerSource(location = { deckFile?.googleFontsLocation(store.document.id) })
    }
    element.textHeightMeasurer = rememberDocumentTextHeightMeasurer(store.document, fontsDir, theme.activeThemeName)
    element.textBaselineMeasurer = rememberDocumentTextBaselineMeasurer(store.document, fontsDir, theme.activeThemeName)
    // The Pair Fonts and Browse Google Fonts sheets (#39), opened from the Theme Type and Design Text font pickers.
    fontSheets.deckDir = deckDir
    fontSheets.fontsDir = fontsDir
    fontSheets.assetsRootDir = assetsRootDir
    element.fontSheets = fontSheets
    // The Design tab and the stage's text tools show colours and type in the theme the stage draws.
    element.stageThemeName = { theme.activeThemeName }
    theme.fontSheets = fontSheets
}
