package dev.sebastiano.ciacola

import dev.sebastiano.ciacola.decks.resolveAppDataRecoveryRoot
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.studio.ActiveDeckSession
import dev.sebastiano.ciacola.studio.openInitialDeckSession
import dev.sebastiano.ciacola.studio.resolveInitialDeckId
import java.nio.file.Path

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
