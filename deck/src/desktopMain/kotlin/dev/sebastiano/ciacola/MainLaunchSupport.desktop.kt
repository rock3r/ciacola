package dev.sebastiano.ciacola

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.decks.resolveAppDataRecoveryRoot
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.buildDocumentStoryboard
import dev.sebastiano.ciacola.studio.ActiveDeckSession
import dev.sebastiano.ciacola.studio.DeckSessionNavigationController
import dev.sebastiano.ciacola.studio.StudioDeckSessionHolder
import dev.sebastiano.ciacola.studio.StudioSafeExit
import dev.sebastiano.ciacola.studio.buildDualPassVideoStoryboard
import dev.sebastiano.ciacola.studio.openInitialDeckSession
import dev.sebastiano.ciacola.studio.resolveInitialDeckId
import dev.sebastiano.ciacola.studio.studioSessionStore
import java.nio.file.Files
import java.nio.file.Path

internal fun buildPdfExportStoryboard(frozenDoc: DeckDocument, stillConfig: DocumentRenderConfig): Storyboard =
    buildDocumentStoryboard(session = RenderSession.forStill(documentSnapshot = frozenDoc), config = stillConfig)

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
        config = stillConfig,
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

internal class VideoExportSessionHolder {
    @Volatile
    var session: RenderSession? = null
}

internal class StudioLaunch(
    val workspaceRoot: Path,
    val rootStoryboardDir: Path,
    val recoveryRootDir: Path,
    val initialSession: ActiveDeckSession,
) {
    /** The active deck session. It outlives any one composition of the Studio window. */
    val sessions = StudioDeckSessionHolder(initialSession)

    /** Restores and saves each deck's slide and build step in `session.json`. */
    val sessionNavigation = DeckSessionNavigationController(studioSessionStore(rootStoryboardDir))

    /** Saves the deck and review comments before any exit, even while the Studio window is stuck. */
    val safeExit = StudioSafeExit(sessions, sessionNavigation = sessionNavigation)

    companion object {
        fun resolve(workspaceRoot: Path, rootStoryboardDir: Path): StudioLaunch {
            val recoveryRootDir = resolveAppDataRecoveryRoot()
            val initialEntry = DeckCatalog.byId(resolveInitialDeckId(rootStoryboardDir))
            return StudioLaunch(
                workspaceRoot = workspaceRoot,
                rootStoryboardDir = rootStoryboardDir,
                recoveryRootDir = recoveryRootDir,
                initialSession = openInitialDeckSession(initialEntry, recoveryRootDir),
            )
        }
    }
}
