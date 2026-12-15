package dev.sebastiano.ciacola

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.render.rememberDocumentTextBaselineMeasurer
import dev.sebastiano.ciacola.document.render.rememberDocumentTextHeightMeasurer
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.design.documentDeckFontFaces
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.documentFontAxisCatalog
import dev.sebastiano.ciacola.studio.resolveDeckFontsDir
import dev.sebastiano.ciacola.timeline.DocumentTimelineController

/**
 * Gives the Design, Theme and Animate inspectors one font axis catalog backed by the renderer's
 * shared font resolver, so their axis sliders only offer the axes the selected face declares, and
 * gives the element inspector the stage's text measurer, so a text edit grows its frame to fit.
 * The Theme dialog's Deck fonts list gets the same resolver, to draw each family in its own face.
 */
@Composable
internal fun WireStudioFontAxisCatalog(
    store: DeckDocumentStore,
    deckSource: DeckSource,
    element: DocumentElementInspectorController,
    theme: DocumentThemeInspectorController,
    timeline: DocumentTimelineController,
) {
    val deckDir by rememberUpdatedState((deckSource as? DeckSource.File)?.file?.toAbsolutePath()?.normalize()?.parent)
    val catalog = remember(store) { documentFontAxisCatalog({ store.document }, { deckDir }) }
    element.fontAxisCatalog = catalog
    theme.fontAxisCatalog = catalog
    theme.deckFontFaces = remember(store) { documentDeckFontFaces({ store.document }, { deckDir }) }
    timeline.fontAxisCatalog = catalog
    val fontsDir = remember(deckSource) { resolveDeckFontsDir(deckSource) }
    element.textHeightMeasurer = rememberDocumentTextHeightMeasurer(store.document, fontsDir)
    element.textBaselineMeasurer = rememberDocumentTextBaselineMeasurer(store.document, fontsDir)
}
