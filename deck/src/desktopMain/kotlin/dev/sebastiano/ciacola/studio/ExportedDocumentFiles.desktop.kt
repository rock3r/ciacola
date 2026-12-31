package dev.sebastiano.ciacola.studio

import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.export.ExportObserver
import dev.bnorm.storyboard.easel.export.ExportOutcome
import dev.sebastiano.ciacola.document.CiacolaDocumentCopy
import dev.sebastiano.ciacola.document.CiacolaDocumentView
import java.nio.file.Path

/**
 * Keeps the files of a `.ciacola` document that is only viewed until its export ends. An export reads images and
 * fonts slide by slide, and the author can open another deck in the meantime. That closes the document, and would
 * delete its files. All other decks keep their files when they close.
 *
 * [openDocument] is the document of the deck on screen. [observer] is told about each export too. Use this on the
 * UI thread only, where the exports start and end.
 */
internal class ExportedDocumentFiles(
    private val observer: ExportObserver,
    private val openDocument: () -> CiacolaDocumentCopy?,
) : ExportObserver by observer {
    private val held = mutableListOf<AutoCloseable>()

    /** [build], for the storyboard of an export that starts now. */
    fun keptFor(build: () -> Storyboard): () -> Storyboard = {
        build().also { (openDocument() as? CiacolaDocumentView)?.let { held += it.keepFiles() } }
    }

    override fun onExportEnded(kind: String, target: Path?, durationMs: Long, outcome: ExportOutcome, error: Throwable?) {
        try {
            observer.onExportEnded(kind, target, durationMs, outcome, error)
        } finally {
            held.forEach { it.close() }
            held.clear()
        }
    }
}
