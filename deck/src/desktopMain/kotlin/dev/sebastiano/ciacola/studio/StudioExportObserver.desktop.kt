package dev.sebastiano.ciacola.studio

import dev.bnorm.storyboard.easel.export.ExportObserver
import dev.bnorm.storyboard.easel.export.ExportOutcome
import dev.sebastiano.ciacola.core.logging.ExportLogObserver
import java.nio.file.Path

/**
 * Writes the app log of each export, as [log] does, and tells the author when the file is ready. The export popup
 * shows progress and failures, but it just closes at the end, and only the save dialog said where the file goes.
 */
internal class StudioExportObserver(
    private val workspace: StudioWorkspaceController,
    private val log: ExportObserver = ExportLogObserver,
) : ExportObserver {
    override fun onExportStarted(kind: String, target: Path, details: String) {
        log.onExportStarted(kind, target, details)
        // An older message can name the file that this export replaces.
        workspace.dismissExportNotice()
    }

    override fun onExportEnded(kind: String, target: Path?, durationMs: Long, outcome: ExportOutcome, error: Throwable?) {
        log.onExportEnded(kind, target, durationMs, outcome, error)
        if (outcome == ExportOutcome.Succeeded && target != null) workspace.showExported(target)
    }
}
