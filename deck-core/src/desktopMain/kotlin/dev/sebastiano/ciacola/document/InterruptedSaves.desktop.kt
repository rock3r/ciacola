package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

// On Windows, a save has a short moment without a file at its place, see [WindowsAtomicFileOps]. When the app or the
// computer stops in that moment, the last saved version has another name. The functions here put it back. On other
// systems there is no such moment, and they do nothing.

/** What the user reads while the last saved version cannot go back. */
internal const val NOT_BACK_YET_TEXT =
    "Another program is using the last saved version, so Studio could not put it back in its place yet."

/** The folder of [DeckFileSync] for [deckFile]. */
internal fun syncFolderOf(deckFile: Path): Path = deckFile.resolveSibling(".${deckFile.fileName}.sync")

/** Whether a save of [file], a deck file or a `.ciacola` document, stopped before its end, or runs now in another Studio. */
internal fun hasInterruptedSave(file: Path, fileOps: AtomicFileOps = NativeAtomicFileOps): Boolean {
    val real = followDeckLink(file).toAbsolutePath().normalize()
    val folder = (if (isCiacolaDocument(real)) real.parent else syncFolderOf(real)) ?: return false
    return fileOps.interruptedExchanges(folder, real).isNotEmpty()
}

/**
 * Whether the deck in [file] can be opened: it is there, or a save that did not end can be finished. Use it instead of
 * a look at the file alone, before Studio says that a deck is gone. It changes nothing.
 */
fun isDeckFileThere(file: Path, fileOps: AtomicFileOps = NativeAtomicFileOps): Boolean =
    // The second look is for a save of another Studio that ended in between.
    Files.isRegularFile(file) || hasInterruptedSave(file, fileOps) || Files.isRegularFile(file)

/** Names a file in the folder of [DeckFileSync] so that its recovery moves it to the kept versions, and never deletes it. */
internal fun newSyncTmpFile(syncDir: Path): Path = syncDir.resolve("${UUID.randomUUID()}.tmp")

/**
 * Puts the deck file at [deckFile] back when a save stopped while it was missing. Returns whether the file is there.
 *
 * Only the Studio that holds the lock of the deck may do this. When another one holds it, the missing file is a save
 * that runs now, so this waits for its end, for at most [waitMs]. It blocks: never call it on the UI thread.
 */
fun restoreDeckFile(
    deckFile: Path,
    fileOps: AtomicFileOps = NativeAtomicFileOps,
    waitMs: Long = SAVE_OF_ANOTHER_STUDIO_MS,
): Boolean {
    val file = followDeckLink(deckFile).toAbsolutePath().normalize()
    val syncDir = syncFolderOf(file)
    val end = System.nanoTime() + waitMs * NANOS_PER_MS
    while (true) {
        if (Files.exists(file)) return true
        if (fileOps.interruptedExchanges(syncDir, file).isEmpty()) return Files.exists(file)
        try {
            SyncDirectoryLock(file.parent, syncDir, syncDir.resolve("quarantine"), syncDir.resolve("lock"), fileOps).use { lock ->
                // The other Studio can have finished before this one got the lock. Then there is nothing to do.
                if (lock.ensureDirectoriesAndAcquire() && Files.notExists(file)) {
                    fileOps.finishInterruptedExchanges(syncDir, file) { newSyncTmpFile(syncDir) }
                    if (Files.exists(file)) CiacolaLoggers.Deck.info("Put {} back after a save that did not end", file)
                }
            }
        } catch (e: IOException) {
            CiacolaLoggers.Deck.warn("Could not put {} back yet: {}", file, technicalCauseOf(e))
        }
        if (Files.exists(file)) return true
        if (System.nanoTime() >= end) return false
        Thread.sleep(LOOK_AGAIN_MS)
    }
}

/**
 * Finishes saves of the `.ciacola` [document] that did not end, so that the document is at its place again. The caller
 * holds the lock of its working copy. Throws when the document cannot go back: it is not gone, so never say so.
 *
 * That lock is only for this computer. On a network disk, another one can save the document right now, so a missing
 * document gets [waitMs] to come back by itself.
 */
internal fun AtomicFileOps.finishDocumentSaves(document: Path, waitMs: Long = SAVE_OF_ANOTHER_STUDIO_MS) {
    val folder = document.parent ?: return
    if (interruptedExchanges(folder, document).isEmpty()) return
    awaitDocument(document, waitMs)
    val wasMissing = Files.notExists(document)
    try {
        finishInterruptedExchanges(folder, document) { attempt -> olderVersionBeside(document, attempt) }
    } catch (e: IOException) {
        // The older version of a document that is there can wait for the next time.
        if (Files.notExists(document)) throw IOException(NOT_BACK_YET_TEXT, e)
        CiacolaLoggers.Deck.warn("Could not finish an older save of {} yet: {}", document, technicalCauseOf(e))
    }
    if (wasMissing) CiacolaLoggers.Deck.info("Put {} back after a save that did not end", document)
}

/** Waits for the end of a save by another Studio, for at most [waitMs]. */
internal fun AtomicFileOps.awaitDocument(document: Path, waitMs: Long = SAVE_OF_ANOTHER_STUDIO_MS) {
    val folder = document.parent ?: return
    val end = System.nanoTime() + waitMs * NANOS_PER_MS
    while (Files.notExists(document) && interruptedExchanges(folder, document).isNotEmpty() && System.nanoTime() < end) {
        Thread.sleep(LOOK_AGAIN_MS)
    }
}

/** A name that the user finds and understands, for a version that has no other place. Each attempt has another number. */
private fun olderVersionBeside(document: Path, attempt: Int): Path {
    val stem = document.fileName.toString().dropLast(CiacolaDocumentFormat.EXTENSION.length)
    val number = if (attempt == 0) "" else " ${attempt + 1}"
    return document.resolveSibling("$stem (older version$number)${CiacolaDocumentFormat.EXTENSION}")
}

private const val SAVE_OF_ANOTHER_STUDIO_MS = 1_000L
private const val LOOK_AGAIN_MS = 50L
private const val NANOS_PER_MS = 1_000_000L
