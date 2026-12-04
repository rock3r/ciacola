package dev.sebastiano.ciacola.core.logging

import dev.bnorm.storyboard.easel.export.ExportObserver
import dev.bnorm.storyboard.easel.export.ExportOutcome
import java.nio.file.Path

/** Writes one app-log line when a PDF or MP4 export starts and one when it ends. */
object ExportLogObserver : ExportObserver {
    override fun onExportStarted(kind: String, target: Path, details: String) {
        CiacolaLoggers.Export.info("{} export started to {}: {}", kind, target, details)
    }

    override fun onExportEnded(kind: String, target: Path?, durationMs: Long, outcome: ExportOutcome, error: Throwable?) {
        val log = CiacolaLoggers.Export
        when (outcome) {
            ExportOutcome.Succeeded -> log.info("{} export finished to {} in {} ms", kind, target, durationMs)
            ExportOutcome.NoFileChosen -> log.info("{} export ended without a file after {} ms", kind, durationMs)
            ExportOutcome.Cancelled -> log.info("{} export cancelled after {} ms ({})", kind, durationMs, target)
            ExportOutcome.Failed -> log.warn("{} export to {} failed after {} ms", kind, target, durationMs, error)
        }
    }
}
