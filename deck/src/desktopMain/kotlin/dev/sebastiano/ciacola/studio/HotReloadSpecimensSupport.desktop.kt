package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.SpecimenCodeReloads
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.refreshCatalogForHotReload
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import kotlinx.coroutines.CoroutineScope

/**
 * Rebuilds built-in specimen registries and invalidates [DeckCatalog] caches after a Compose Hot
 * Reload pass, then publishes the new [SpecimenCodeReloads.generation].
 *
 * The hot-reload agent calls this on the UI thread after it redefines the classes and before any
 * recomposition. Every specimen view reads the generation, so in the next frame each view recomposes
 * before the specimen content inside it and swaps an outdated declaration for the rebuilt one.
 */
internal fun refreshSpecimensAfterHotReload() {
    SpecimenCodeReloads.beginReload()
    AllDocumentDecks.refreshSpecimens()
    DeckCatalog.refreshCatalogForHotReload()
    SpecimenCodeReloads.publish()
}

/**
 * Merges [discovered] catalog entries with session-opened external decks while refreshing their
 * specimen registries from [AllDocumentDecks] after any hot reload.
 */
internal fun mergeDiscoveredAndExternalDecks(
    discovered: List<DeckEntry>,
    sessionOpenedExternalDecks: List<DeckEntry>,
): List<DeckEntry> {
    val extras = sessionOpenedExternalDecks.mapNotNull { ext ->
        if (discovered.any { d -> d.id == ext.id && d.externalFilePath == ext.externalFilePath }) {
            null
        } else {
            val fresh = AllDocumentDecks.resolveSpecimensForDeck(ext.id)
            if (ext.specimens === fresh) ext else ext.copy(specimens = fresh)
        }
    }
    return discovered + extras
}

/**
 * Propagates hot-reloaded [activeSpecimens] into validation, sync, inspector, lint, and timeline
 * controllers in place without resetting Animatic navigation or undo history.
 */
@Composable
internal fun HotReloadSpecimensSyncEffect(
    activeSpecimens: DeckSpecimenRegistry,
    store: DeckDocumentStore,
    fileSync: DeckFileSync?,
    elementController: DocumentElementInspectorController,
    lintController: DocumentDeckLintController,
    timelineController: DocumentTimelineController,
    appScope: CoroutineScope,
) {
    LaunchedEffect(
        store,
        fileSync,
        elementController,
        lintController,
        timelineController,
        activeSpecimens,
    ) {
        store.configureValidation(specimens = activeSpecimens)
        fileSync?.updateSpecimens(activeSpecimens)
        elementController.updateSpecimens(activeSpecimens)
        timelineController.updateSpecimens(activeSpecimens)
        val presentedSlideId = timelineController.currentPresentedSlideId
            ?: elementController.activeSlideId.takeIf { it.isNotEmpty() }
        val rawSlideIndex = presentedSlideId?.let { id ->
            store.document.slides.indexOfFirst { it.id == id }.takeIf { it >= 0 }
        } ?: timelineController.currentPresentedSceneIndex
        lintController.updateSpecimens(
            newSpecimens = activeSpecimens,
            reauditScope = appScope,
            currentSlideIndex = rawSlideIndex,
        )
    }
}
