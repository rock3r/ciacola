package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.decks.loadClasspathDeckDocument
import dev.sebastiano.ciacola.decks.resolveDeckSource
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckMigrations
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.studio.StudioWorkspaceController
import dev.sebastiano.ciacola.studio.loopTimelineScrubMillis
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import java.nio.file.Files
import java.nio.file.Path

/** The source of [deck]: its file in [decksDir] when one is given, otherwise the bundled resource. */
internal fun qaDeckSource(deck: DeckEntry, decksDir: Path?): DeckSource =
    if (decksDir != null) {
        resolveDeckSource(deck, decksDirProperty = decksDir.toString())
    } else {
        DeckSource.Resource(
            resourcePath = deck.resourcePath,
            assetsResourceDir = deck.assetsResourceDir,
        )
    }

/** The folder or resource folder that holds the assets of [deck]. */
internal fun qaAssetsRootDir(deckSource: DeckSource, deck: DeckEntry): String =
    when (deckSource) {
        is DeckSource.File -> (deckSource.assetsDir ?: deckSource.file.toAbsolutePath().normalize().parent)?.toString()
            ?: deck.assetsResourceDir
        is DeckSource.Resource -> deckSource.assetsResourceDir
    }

/**
 * The document that a QA Studio session opens with, and its specimens: from [documentFactory] when
 * a test passes one, otherwise decoded from the deck file or loaded from the classpath.
 */
internal fun qaInitialDocument(
    deck: DeckEntry,
    documentFactory: QaDocumentFactory?,
    deckSource: DeckSource,
): Pair<DeckDocument, DeckSpecimenRegistry> =
    if (documentFactory != null) {
        documentFactory()
    } else if (deckSource is DeckSource.File) {
        val raw = Files.readString(deckSource.file, java.nio.charset.StandardCharsets.UTF_8)
        val decoded = DeckDocumentCodec.decode(
            rawText = raw,
            specimens = deck.specimens,
            migrations = DeckMigrations.Default,
        )
        val doc = (decoded as? DeckDecodeResult.Success)?.document
            ?: loadClasspathDeckDocument(deck)
        doc to deck.specimens
    } else {
        loadClasspathDeckDocument(deck) to deck.specimens
    }

/**
 * A Presenter preview session. It follows the playhead while Studio is open or a timeline gesture
 * runs, and the open loop timeline while Studio is open.
 */
internal fun qaPresenterPreviewSession(
    store: DeckDocumentStore,
    studioWorkspace: StudioWorkspaceController,
    timelineController: DocumentTimelineController,
    freeClockMillis: () -> Long,
): RenderSession =
    RenderSession.forPresent(
        store = store,
        freeClockMillis = freeClockMillis,
        masterPlayheadMillis = {
            if (studioWorkspace.isStudioOpen || timelineController.hasActiveGesture) {
                timelineController.playheadMs.toLong()
            } else {
                null
            }
        },
        subCompositionScrubMillis = { loopTimelineScrubMillis(studioWorkspace.isStudioOpen, timelineController, it) },
    )
