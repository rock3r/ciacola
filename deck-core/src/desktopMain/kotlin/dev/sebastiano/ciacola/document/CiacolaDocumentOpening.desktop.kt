package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import dev.sebastiano.ciacola.document.CiacolaDocumentException.Reason
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/** The result of [openCiacolaDocument]. */
sealed interface CiacolaDocumentOpening {
    /** Studio edits the unpacked deck file, and [sync] writes the changes back. */
    class Editable(val sync: CiacolaDocumentSync) : CiacolaDocumentOpening

    /** The unpacked deck file is for viewing only. [reason] tells the user why. */
    class ReadOnly(val view: CiacolaDocumentView, val reason: String) : CiacolaDocumentOpening

    /** There is no deck to show. [message] tells the user why. */
    class Unusable(val message: String, val isNewerVersion: Boolean) : CiacolaDocumentOpening
}

/**
 * The unpacked files of a document that opened read-only. They are in a temporary folder, which [close] deletes.
 * While something still holds the files, see [keepFiles], the last one to let go deletes them.
 */
class CiacolaDocumentView internal constructor(
    override val document: Path,
    private val folder: Path,
    override val deckFile: Path,
) : CiacolaDocumentCopy {
    private val lock = Any()
    private var holds = 0
    private var isClosed = false

    /** Keeps the files, also after [close], until the result is closed. For example, a running export still reads them. */
    fun keepFiles(): AutoCloseable {
        synchronized(lock) { holds++ }
        val isReleased = AtomicBoolean()
        return AutoCloseable {
            if (isReleased.compareAndSet(false, true)) deleteWhenUnused { holds-- }
        }
    }

    override fun close() = deleteWhenUnused { isClosed = true }

    @OptIn(ExperimentalPathApi::class)
    private fun deleteWhenUnused(change: () -> Unit) {
        val isUnused = synchronized(lock) {
            change()
            isClosed && holds == 0
        }
        if (isUnused) runCatching { folder.deleteRecursively() }
    }
}

/**
 * Opens [document] for Studio. It unpacks the document into its own folder in [dataDir], always the same one. When
 * that folder has changes that the document does not have, for example after a crash, Studio goes on from them.
 *
 * Reads and writes whole files: never call it on the UI thread. It does not throw for a document that cannot be
 * opened, see [CiacolaDocumentOpening.Unusable]. [hasUnsavedEdits] must be safe to call from any thread.
 */
fun openCiacolaDocument(
    document: Path,
    dataDir: Path,
    recoveryRootDir: Path,
    hasUnsavedEdits: () -> Boolean,
    options: CiacolaDocumentSyncOptions = CiacolaDocumentSyncOptions(),
): CiacolaDocumentOpening {
    val shown = document.toAbsolutePath().normalize()
    val real = realDocumentPath(shown)
    val copy = CiacolaWorkingCopy(real, workingCopyFolder(dataDir, real), options.fileOps)
    var keepsLock = false
    return try {
        if (!lockWithin(copy, options.lockWaitMs)) {
            return openForViewing(shown, real, options, "Another Studio has ${shown.fileName} open, so you can only view it here.")
        }
        // Before anything looks for the document: a save that did not end can have left it under another name.
        options.fileOps.finishDocumentSaves(real)
        val start = prepare(copy, real)
        val hasEdits = start != SyncState.Saved
        if (!hasEdits && !isWritable(real)) {
            return openForViewing(shown, real, options, "Studio may not write ${shown.fileName}, or its folder, so you can only view it.")
        }
        val sync = CiacolaDocumentSync(shown, copy, recoveryRootDir, start, options, hasUnsavedEdits)
        keepsLock = true
        CiacolaDocumentOpening.Editable(sync)
    } catch (e: IOException) {
        CiacolaLoggers.Deck.warn("Could not open {}: {}", shown, e::class.simpleName)
        unusable(shown, e)
    } finally {
        if (!keepsLock) copy.close()
    }
}

/**
 * Call this after a new document was written at [document]. An older document with this path can have left edits in
 * [dataDir], for example when it was deleted while Studio had it open. They do not belong to the new one, so they go
 * into a full copy in [recoveryRootDir], and the next open reads the new document.
 *
 * Returns the copy, or `null` when there were no such edits. When the copy cannot be made, or another Studio has the
 * document open, everything stays as it is. Reads and writes whole files: never call it on the UI thread.
 */
fun setAsideOldEdits(
    document: Path,
    dataDir: Path,
    recoveryRootDir: Path,
    options: CiacolaDocumentSyncOptions = CiacolaDocumentSyncOptions(),
): Path? {
    val shown = document.toAbsolutePath().normalize()
    val real = realDocumentPath(shown)
    val folder = workingCopyFolder(dataDir, real)
    if (!Files.isDirectory(folder)) return null
    return try {
        CiacolaWorkingCopy(real, folder, options.fileOps).use { copy ->
            if (lockWithin(copy, options.lockWaitMs)) setAsideEditsOf(copy, shown, recoveryRootDir, options) else null
        }
    } catch (e: IOException) {
        CiacolaLoggers.Deck.warn("Could not set the old edits of {} aside: {}", shown, e::class.simpleName)
        null
    }
}

private fun setAsideEditsOf(
    copy: CiacolaWorkingCopy,
    document: Path,
    recoveryRootDir: Path,
    options: CiacolaDocumentSyncOptions,
): Path? {
    val stored = copy.loadState()
    if (stored == null || stored.replacing || !copy.hasLocalEdits()) return null
    // Taken before the copy: a file that changes after this still counts as an edit.
    val fingerprint = copy.fingerprint()
    val bytes = Files.readAllBytes(copy.deckFile)
    val deck = (decodeDeckBytes(bytes) as? DeckDecodeResult.Success)?.document ?: throw IOException("The deck is not valid")

    val recoveryDir = Files.createDirectories(SyncFilesHelper.deckRecoveryDir(recoveryRootDir, document))
    storeDeckPath(recoveryDir, document)
    val name = "${options.clock.wallTimeMillis()}-replaced-${UUID.randomUUID().toString().take(8)}"
    val target = recoveryDir.resolve(name + CiacolaDocumentFormat.EXTENSION)
    packDeck(copy.deckFile, bytes, deck, target, allowMissing = true, writer = CiacolaDocumentWriter(fileOps = options.fileOps))
    // Without edits and with an unknown document, the next open unpacks the new one.
    copy.saveState(stored.copy(sha256 = null, notWrittenBack = false, writingSha256 = null, fingerprint = fingerprint))
    return target
}

/** A Studio that closes the document at this moment releases the lock soon. */
private fun lockWithin(copy: CiacolaWorkingCopy, waitMs: Long): Boolean {
    val end = System.nanoTime() + waitMs * 1_000_000L
    while (!copy.tryLock()) {
        if (System.nanoTime() >= end) return false
        Thread.sleep(LOCK_RETRY_MS)
    }
    return true
}

private const val LOCK_RETRY_MS = 50L

/** Makes the unpacked files ready, and returns the state to start with. [SyncState.Saved] means no local edits. */
private fun prepare(copy: CiacolaWorkingCopy, document: Path): SyncState {
    val stored = copy.loadState()
    if (stored != null && !stored.replacing) copy.gatherAssets()
    if (stored == null || stored.replacing || !copy.hasLocalEdits()) {
        val isCurrent = stored != null && !stored.replacing && stored.sha256 == sha256OfFile(document)
        if (!isCurrent) copy.readDocument().use { copy.install(it, expectedFingerprint = null) }
        return SyncState.Saved
    }

    // From here on, nothing may replace the unpacked files without a question.
    if (!stored.notWrittenBack) copy.saveState(stored.copy(notWrittenBack = true))
    if (!Files.exists(document)) {
        return SyncState.WriteFailed(WriteFailure.FileMissing(folderMissing = !Files.isDirectory(document.parent)))
    }
    val hash = sha256OfFile(document)
    if (hash == stored.sha256) return SyncState.Dirty
    if (hash == stored.writingSha256) {
        copy.saveState(checkNotNull(copy.state).copy(sha256 = hash, writingSha256 = null))
        return SyncState.Dirty
    }
    return SyncState.Conflict(
        ConflictInfo(
            kind = ConflictKind.Unwritten,
            targetPath = document.toString(),
            theirsPath = document.toString(),
            theirsHash = hash,
            reason = conflictReason(document),
        ),
    )
}

/** The user should know when the changed document cannot be opened: then there is nothing to load from it. */
private fun conflictReason(document: Path): String = try {
    CiacolaDocumentReader.open(document).close()
    "${document.fileName} was changed while Studio still had edits for it."
} catch (e: IOException) {
    documentErrorMessage(document, e)
}

private fun isWritable(document: Path): Boolean =
    Files.isWritable(document) && document.parent?.let(Files::isWritable) != false

private fun openForViewing(
    shown: Path,
    real: Path,
    options: CiacolaDocumentSyncOptions,
    reason: String,
): CiacolaDocumentOpening {
    val folder = Files.createTempDirectory("ciacola-view-")
    var isOpen = false
    try {
        val copy = CiacolaWorkingCopy(real, folder, options.fileOps)
        // The Studio that has the document open can be in the middle of a save.
        options.fileOps.awaitDocument(real)
        copy.readDocument().use { copy.install(it, expectedFingerprint = null) }
        isOpen = true
        return CiacolaDocumentOpening.ReadOnly(CiacolaDocumentView(shown, folder, copy.deckFile), reason)
    } catch (e: IOException) {
        return unusable(shown, e)
    } finally {
        if (!isOpen) CiacolaDocumentView(shown, folder, folder).close()
    }
}

private fun unusable(document: Path, error: IOException) = CiacolaDocumentOpening.Unusable(
    message = documentErrorMessage(document, error),
    isNewerVersion = (error as? CiacolaDocumentException)?.reason == Reason.NewerVersion,
)

/** Shows in [store] that [document] could not be opened. */
fun CiacolaDocumentOpening.Unusable.reportTo(store: DeckDocumentStore, document: Path) {
    if (isNewerVersion) {
        // The reader does not say which newer version it is, and nothing shows the number.
        store.markReadOnlyNewerFormat(
            foundVersion = CiacolaDocumentFormat.CONTAINER_VERSION + 1,
            supportedVersion = CiacolaDocumentFormat.CONTAINER_VERSION,
            message = message,
        )
    } else {
        store.markLoadInvalid(
            listOf(
                DocumentIssue(
                    severity = IssueSeverity.LoadError,
                    code = "DOCUMENT_NOT_OPENED",
                    address = document.toString(),
                    message = message,
                ),
            ),
        )
    }
}
