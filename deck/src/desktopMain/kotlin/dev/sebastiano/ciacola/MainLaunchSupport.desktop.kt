package dev.sebastiano.ciacola

import androidx.compose.runtime.mutableStateListOf
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.decks.resolveAppDataRecoveryRoot
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.buildDocumentStoryboard
import dev.sebastiano.ciacola.document.render.createDocumentFontResolver
import dev.sebastiano.ciacola.inspector.lint.closeSharedDeckCheckScenes
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.studio.ActiveDeckSession
import dev.sebastiano.ciacola.studio.DeckSessionNavigationController
import dev.sebastiano.ciacola.studio.StudioDeckSessionHolder
import dev.sebastiano.ciacola.studio.StudioSafeExit
import dev.sebastiano.ciacola.studio.buildDualPassVideoStoryboard
import dev.sebastiano.ciacola.studio.openInitialDeckSession
import dev.sebastiano.ciacola.studio.resolveDeckFontsDir
import dev.sebastiano.ciacola.studio.resolveInitialDeck
import dev.sebastiano.ciacola.studio.studioSessionStore
import dev.sebastiano.ciacola.studio.preOpenDeckSession
import java.nio.file.Files
import java.nio.file.Path
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun buildPdfExportStoryboard(frozenDoc: DeckDocument, stillConfig: DocumentRenderConfig): Storyboard =
    buildDocumentStoryboard(session = RenderSession.forStill(documentSnapshot = frozenDoc), config = stillConfig)

/** A video is for others to watch, so it has full motion also when this Mac or Studio reduces motion. */
internal fun buildVideoExportStoryboard(
    frozenDoc: DeckDocument,
    stillConfig: DocumentRenderConfig,
    videoExportSessionHolder: VideoExportSessionHolder,
): Storyboard {
    val measurementSession = RenderSession.forVideo(documentSnapshot = frozenDoc)
    val renderSession = RenderSession.forVideo(documentSnapshot = frozenDoc)
    videoExportSessionHolder.session = renderSession
    return buildDualPassVideoStoryboard(
        frozenDoc = frozenDoc,
        config = stillConfig.copy(reducedMotion = false),
        measurementSession = measurementSession,
        renderSession = renderSession,
    )
}

internal fun resolveDeckFilePath(deckSource: DeckSource, workspaceRoot: Path): String? =
    when (deckSource) {
        is DeckSource.File -> deckSource.file.toAbsolutePath().normalize().toString()
        is DeckSource.Resource -> workspaceRoot.resolve("deck/src/desktopMain/resources")
            .resolve(deckSource.resourcePath)
            .takeIf { Files.isRegularFile(it) }
            ?.toAbsolutePath()
            ?.normalize()
            ?.toString()
    }

/**
 * Tells this store which deck is open. Its prompts for an agent then name the file to edit, or say why there is none.
 * [deckFilePath] is the result of [resolveDeckFilePath] for [source].
 */
internal fun ReviewCommentStore.followOpenDeck(deckId: String, source: DeckSource, deckFilePath: String?) {
    defaultDeckId = deckId
    defaultDeckFilePath = deckFilePath
    viewedDocument = (source as? DeckSource.File)?.takeIf { it.isView }?.document
}

internal class VideoExportSessionHolder {
    @Volatile
    var session: RenderSession? = null
}

internal class StudioLaunch(
    val workspaceRoot: Path,
    val rootStoryboardDir: Path,
    val recoveryRootDir: Path,
    val initialSession: ActiveDeckSession,
    /** The decks outside the catalog that were opened in this run. The deck list shows them too. */
    val openedExternalDecks: MutableList<DeckEntry>,
    /** Whether the user chose the first deck in this run. Studio then remembers it, as it does after a switch. */
    val firstDeckWasChosen: Boolean = false,
) {
    /** The active deck session. It outlives any one composition of the Studio window. */
    val sessions = StudioDeckSessionHolder(initialSession)

    /** Restores and saves each deck's slide and build step in `session.json`. */
    val sessionNavigation = DeckSessionNavigationController(studioSessionStore(rootStoryboardDir))

    /** Saves the deck and review comments before any exit, even while the Studio window is stuck. */
    val safeExit = StudioSafeExit(sessions, sessionNavigation = sessionNavigation)

    /**
     * Builds the first deck's font resolver on a background thread, while AWT and the first window
     * start. Loading and parsing the deck's font files took 150 to 300 ms on the UI thread during the
     * first composition. The shared resolver cache hands the result to the UI thread, which waits for
     * the build that is already running instead of starting its own.
     */
    fun prewarmFontResolver() {
        val document = initialSession.store.document
        if (document.fonts.isEmpty()) return
        val fontsDir = resolveDeckFontsDir(initialSession.source)
        thread(name = "ciacola-font-resolver-prewarm", isDaemon = true) {
            runCatching { createDocumentFontResolver(document, fontsDir) }
        }
    }

    /** Closes what outlives the Studio window on exit: the deck session and the deck check's shared scenes. */
    fun close() {
        sessions.close()
        closeSharedDeckCheckScenes()
    }

    companion object {
        fun resolve(
            workspaceRoot: Path,
            rootStoryboardDir: Path,
            chooseDeck: (opened: MutableList<DeckEntry>) -> DeckEntry = { resolveInitialDeck(rootStoryboardDir, opened = it) },
        ): StudioLaunch {
            val recoveryRootDir = resolveAppDataRecoveryRoot()
            val openedExternalDecks = mutableStateListOf<DeckEntry>()
            val initialEntry = chooseDeck(openedExternalDecks)
            return StudioLaunch(
                workspaceRoot = workspaceRoot,
                rootStoryboardDir = rootStoryboardDir,
                recoveryRootDir = recoveryRootDir,
                initialSession = openInitialDeckSession(initialEntry, recoveryRootDir),
                openedExternalDecks = openedExternalDecks,
            )
        }

        /**
         * Opens [chosen], a deck that the user chose while no deck was open. Call it from a coroutine,
         * never while composing: the deck's snapshot state must live in the global snapshot.
         */
        suspend fun openChosen(workspaceRoot: Path, rootStoryboardDir: Path, chosen: DeckEntry): StudioLaunch {
            val recoveryRootDir = resolveAppDataRecoveryRoot()
            val openedExternalDecks = mutableStateListOf<DeckEntry>()
            val listed = withContext(Dispatchers.IO) { listFirstDeck(chosen, openedExternalDecks) }
            // It releases the file lock itself when this is cancelled, so nothing may suspend after it.
            val session = preOpenDeckSession(listed, recoveryRootDir, loadToken = 0)
            return StudioLaunch(workspaceRoot, rootStoryboardDir, recoveryRootDir, session, openedExternalDecks, firstDeckWasChosen = true)
        }
    }
}
