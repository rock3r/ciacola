package dev.sebastiano.ciacola.document

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import dev.sebastiano.ciacola.document.CiacolaDocumentException.Reason
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * What an open `.ciacola` document holds while Studio shows it. [close] releases it. It never writes the document,
 * so write the changes back first.
 */
sealed interface CiacolaDocumentCopy : AutoCloseable {
    /** The document, as the user knows it. */
    val document: Path

    /** The unpacked deck file. Only the code that edits it, and coding agents, may see this path. */
    val deckFile: Path
}

/** Settings of [CiacolaDocumentSync]. Tests change them. */
class CiacolaDocumentSyncOptions(
    val clock: SyncClock = SyncClock.System,
    /** How long the unpacked files must stay the same before Studio writes a document of this size, in bytes. */
    val quietTimeMs: (documentBytes: Long) -> Long = ::documentQuietTimeMs,
    val pollIntervalMs: Long = 500L,
    val lockWaitMs: Long = 1_000L,
    val fileOps: AtomicFileOps = NativeAtomicFileOps,
    val dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
)

/** A write back writes the whole document again, so a large one waits longer. */
internal fun documentQuietTimeMs(documentBytes: Long): Long = when {
    documentBytes < 5 * MEGABYTE -> 2_000L
    documentBytes < 50 * MEGABYTE -> 10_000L
    documentBytes < 500 * MEGABYTE -> 30_000L
    else -> 60_000L
}

private const val MEGABYTE = 1024L * 1024L

/** How long a failed save waits, without a new edit, before the next attempt. [FailedSaveRetry] uses it too. */
internal const val FAILED_WRITE_RETRY_MS = 30_000L
private const val MISSING_DOCUMENT_GRACE_MS = 3_000L

/**
 * Keeps one `.ciacola` document and its unpacked files the same.
 *
 * Studio edits the unpacked deck file with [DeckFileSync]. This class sees each change to an unpacked file, and
 * writes the document back after a quiet time, or at once with [writeBackNow]. It also sees when something else
 * changes the document. Without local changes, it unpacks the new document. With them, [sync] becomes a
 * [SyncState.Conflict], and the user chooses [keepMine] or [takeTheirs].
 *
 * The document is only replaced while it is still the one that Studio read or wrote last.
 */
class CiacolaDocumentSync internal constructor(
    override val document: Path,
    private val copy: CiacolaWorkingCopy,
    private val recoveryRootDir: Path,
    initial: SyncState,
    private val options: CiacolaDocumentSyncOptions,
    /** Whether Studio has edits that are not in the unpacked deck file yet. */
    private val hasUnsavedEdits: () -> Boolean,
) : CiacolaDocumentCopy {
    private val clock = options.clock
    private val writer = CiacolaDocumentWriter(fileOps = options.fileOps)
    private val mutex = Mutex()
    private var job: Job? = null

    @Volatile
    private var isClosed = false

    /** The document at the last check. `null` makes the next check read it. */
    private var lastStat: TargetStat? = null
    private var lastFingerprint: String? = null
    private var lastChangeMs = clock.monotonicTimeMillis()
    private var lastFailureMs = 0L
    private var missingSinceMs: Long? = null

    /** The changed document that the user chose to replace with [keepMine], while that write is still to do. */
    private var chosenToReplaceSha256: String? = null

    /** The user chose Studio's version, and it is not in the document yet. So no other version replaces it without a question. */
    private var isStudioVersionChosen = false

    /** The cause of the last failed write in the log. The same one comes back at every new attempt. */
    private var lastLoggedCause: String? = null

    /** The conflict is only there because of an edit that was not in the unpacked files, such as a drag. */
    private var isHeldForUnsavedEdit = false

    override val deckFile: Path = copy.deckFile

    /** The folder of the full copies that [keepMine], [takeTheirs] and [saveRecoveryCopy] make. */
    val recoveryDir: Path = SyncFilesHelper.deckRecoveryDir(recoveryRootDir, document)

    /** The state of the document. The state of the unpacked deck file is in its [DeckDocumentStore]. */
    var sync: SyncState by mutableStateOf(initial)
        private set

    private fun updateSync(next: SyncState) {
        if (sync != next) Snapshot.withMutableSnapshot { sync = next }
    }

    /** Watches the unpacked files and the document until [scope] ends. */
    fun startBackgroundSync(scope: CoroutineScope) {
        if (job?.isActive == true || isClosed) return
        job = scope.launch(options.dispatcher) {
            while (isActive && !isClosed) {
                delay(options.pollIntervalMs)
                try {
                    locked { if (!isClosed) checkOnce() }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    CiacolaLoggers.Deck.warn("Could not check {}: {}", document, e::class.simpleName)
                }
            }
        }
    }

    private fun checkOnce() {
        copy.handOverOlderDecks(::keepDisplacedDeck)
        val hasEdits = noteLocalEdits()
        checkAgainAfterCancelledEdit()
        checkDocument()
        // The version that the user chose to keep can have no new edits.
        if ((!hasEdits && chosenToReplaceSha256 == null) || hasUnsavedEdits()) return
        val now = clock.monotonicTimeMillis()
        val quietTime = options.quietTimeMs(lastStat?.size ?: 0L)
        val mayWrite = when (val state = sync) {
            SyncState.Dirty -> true
            // A new change can be the fix, such as a deck file that is valid again.
            is SyncState.WriteFailed -> state.failure !is WriteFailure.FileMissing &&
                (lastChangeMs > lastFailureMs || now - lastFailureMs >= FAILED_WRITE_RETRY_MS)
            else -> false
        }
        if (mayWrite && now - lastChangeMs >= quietTime) writeBack(replaceableSha256())
    }

    /** The document that a write may replace: the one that Studio knows, or the one that the user chose to replace. */
    private fun replaceableSha256(): String? = chosenToReplaceSha256 ?: copy.state?.sha256

    /** Stores the first change, so that a crash cannot hide it. Returns whether the document lacks a change. */
    private fun noteLocalEdits(): Boolean {
        val state = copy.state ?: return false
        val fingerprint = copy.fingerprint()
        if (fingerprint != lastFingerprint) {
            if (lastFingerprint != null || fingerprint != state.fingerprint) lastChangeMs = clock.monotonicTimeMillis()
            lastFingerprint = fingerprint
        }
        if (!state.notWrittenBack) {
            if (fingerprint == state.fingerprint) {
                if (sync == SyncState.Dirty && !hasUnsavedEdits() && chosenToReplaceSha256 == null) updateSync(SyncState.Saved)
                return false
            }
            // Without the state file, the folder was deleted. Writing it again would hide that.
            if (copy.isIntact) copy.saveState(state.copy(notWrittenBack = true))
        }
        if (sync == SyncState.Saved) updateSync(SyncState.Dirty)
        return true
    }

    /** When the user cancels the drag that held a changed document, there is nothing to choose any more. */
    private fun checkAgainAfterCancelledEdit() {
        // An edit that is saved reaches the unpacked file first, so the second read always sees it.
        if (!isHeldForUnsavedEdit || hasUnsavedEdits()) return
        isHeldForUnsavedEdit = false
        if (sync is SyncState.Conflict && !copy.hasLocalEdits()) lastStat = null
    }

    /** Looks for a change of the document that something else made. [force] reads it also when size and time are the same. */
    private fun checkDocument(force: Boolean = false) {
        val stat = TargetStat.readOrNull(document) ?: statAfterUnfinishedSave()
        if (stat == null) {
            reportMissing(atOnce = force)
            return
        }
        missingSinceMs = null
        if (!force && stat == lastStat) return
        val hash = try {
            sha256OfFile(document)
        } catch (_: IOException) {
            // It can be in the middle of a change. The next check reads it again.
            return
        }
        if (TargetStat.readOrNull(document) != stat) return
        lastStat = stat
        adoptOwnWrite(hash)
        val hasEdits = copy.hasLocalEdits() || hasUnsavedEdits()
        val isMissing = (sync as? SyncState.WriteFailed)?.failure is WriteFailure.FileMissing
        // The user chose already what happens to this version.
        if (hash == chosenToReplaceSha256) {
            if (isMissing) updateSync(SyncState.Dirty)
            return
        }
        // The choice was about another version, so the user must choose again.
        chosenToReplaceSha256 = null
        when {
            hash == copy.state?.sha256 ->
                if (isMissing || isStudioVersionChosen || sync is SyncState.Conflict) {
                    isStudioVersionChosen = false
                    updateSync(if (hasEdits) SyncState.Dirty else SyncState.Saved)
                }
            hasEdits || isStudioVersionChosen -> setConflict(hash, "${document.fileName} was changed outside Studio.")
            else -> reload(hash)
        }
    }

    /** Windows can stop a save halfway, also one of another computer. The document is then not gone, so it goes back. */
    private fun statAfterUnfinishedSave(): TargetStat? {
        if (!hasInterruptedSave(copy.document, options.fileOps)) return null
        try {
            options.fileOps.finishDocumentSaves(copy.document)
        } catch (e: IOException) {
            CiacolaLoggers.Deck.warn("Could not put {} back yet: {}", document, technicalCauseOf(e))
        }
        return TargetStat.readOrNull(document)
    }

    /** After a crash, or an error late in a write, the document can already be the one that Studio wrote. */
    private fun adoptOwnWrite(hash: String) {
        val state = copy.state ?: return
        if (state.writingSha256 == hash && state.sha256 != hash) copy.saveState(state.copy(sha256 = hash, writingSha256 = null))
    }

    /** Some programs replace a file by deleting it first, so a missing document is only reported after a moment. */
    private fun reportMissing(atOnce: Boolean) {
        lastStat = null
        val now = clock.monotonicTimeMillis()
        val since = missingSinceMs ?: now.also { missingSinceMs = it }
        if (!atOnce && now - since < MISSING_DOCUMENT_GRACE_MS) return
        if (hasInterruptedSave(copy.document, options.fileOps)) {
            // Its last version is still there, so nobody should make a new one. The next check tries again.
            updateSync(SyncState.WriteFailed(WriteFailure.BeforeExchange(NOT_BACK_YET_TEXT)))
            return
        }
        updateSync(SyncState.WriteFailed(WriteFailure.FileMissing(folderMissing = document.parent?.let(Files::isDirectory) == false)))
    }

    private fun setConflict(hash: String, reason: String) {
        isHeldForUnsavedEdit = !isStudioVersionChosen && !copy.hasLocalEdits() && hasUnsavedEdits()
        updateSync(
            SyncState.Conflict(
                ConflictInfo(
                    kind = ConflictKind.Unwritten,
                    targetPath = document.toString(),
                    theirsPath = document.toString(),
                    theirsHash = hash,
                    reason = reason,
                ),
            ),
        )
    }

    private fun reload(hash: String) {
        try {
            copy.readDocument().use { incoming ->
                // A large document takes a while to unpack, and the user can edit the deck in that time.
                if (!hasUnsavedEdits() && copy.install(incoming, copy.state?.fingerprint, ::keepDisplacedDeck)) {
                    noteInSync()
                    CiacolaLoggers.Deck.info("Loaded {} again after a change outside Studio", document)
                } else {
                    setConflict(hash, "${document.fileName} was changed outside Studio.")
                }
            }
        } catch (e: IOException) {
            // The user still has the deck as it was. The next change of the document is read again.
            CiacolaLoggers.Deck.warn("Could not load {} again: {}", document, e::class.simpleName)
            setConflict(hash, documentErrorMessage(document, e))
        }
    }

    private fun noteInSync() {
        chosenToReplaceSha256 = null
        isStudioVersionChosen = false
        lastLoggedCause = null
        lastFingerprint = copy.state?.fingerprint
        updateSync(SyncState.Saved)
    }

    private fun keepDisplacedDeck(bytes: ByteArray) {
        SyncFilesHelper.writeRecoveryCopy(recoveryRootDir, copy.deckFile, bytes, "replaced", clock, options.fileOps).getOrThrow()
    }

    /** Writes the document. It only replaces the one with [expectedSha256]. `null` means that no document may be there. */
    private fun writeBack(expectedSha256: String?) {
        val startNanos = System.nanoTime()
        try {
            // Taken first: a change during the write makes the next write back.
            val fingerprint = copy.fingerprint()
            val packed = pack(document, expectedSha256) { sha256 ->
                copy.saveState(checkNotNull(copy.state).copy(notWrittenBack = true, writingSha256 = sha256))
            }
            copy.saveState(
                checkNotNull(copy.state).copy(
                    sha256 = packed.sha256,
                    notWrittenBack = false,
                    writingSha256 = null,
                    fingerprint = fingerprint,
                ),
            )
            // The next check reads the document, so it also sees a change that came right after this write.
            lastStat = null
            noteInSync()
            CiacolaLoggers.Deck.info(
                "Wrote {} ({} files) in {} ms", document, packed.fileCount, CiacolaLoggers.elapsedMs(startNanos),
            )
        } catch (e: Exception) {
            val cause = technicalCauseOf(e)
            if (cause != lastLoggedCause) CiacolaLoggers.Deck.warn("Writing {} failed: {}", document, cause)
            lastLoggedCause = cause
            if ((e as? CiacolaDocumentException)?.reason == Reason.ChangedOutside) {
                checkDocument(force = true)
                // Such as a file that changes back at once. The next check decides.
                if (sync == SyncState.Saved || sync == SyncState.Dirty) updateSync(SyncState.Dirty)
            } else {
                lastFailureMs = clock.monotonicTimeMillis()
                val failure = WriteFailure.BeforeExchange(
                    message = documentErrorMessage(document, e),
                    waitsForChange = e is UnusableDeckException,
                    technicalCause = cause,
                )
                updateSync(SyncState.WriteFailed(failure))
            }
        }
    }

    private fun pack(target: Path, expectedSha256: String?, onReady: (String) -> Unit = {}): PackedDeck {
        if (!copy.isIntact) throw UnusableDeckException("Studio's own files of this document were deleted. Close the deck to keep your edits in a recovery copy.")
        val bytes = Files.readAllBytes(copy.deckFile)
        val deck = when (val decoded = decodeDeckBytes(bytes)) {
            is DeckDecodeResult.Success -> decoded.document
            is DeckDecodeResult.Failure -> throw UnusableDeckException("the deck in it is not valid.")
            is DeckDecodeResult.ReadOnlyNewerFormat -> throw UnusableDeckException(decoded.message)
        }
        return packDeck(
            copy.deckFile, bytes, deck, target,
            overwrite = expectedSha256 != null,
            // A deck can use an image that is not there. That is no reason to keep the edits out of the document.
            allowMissing = true,
            writer = writer,
            expectedSha256 = expectedSha256,
            onReady = onReady,
        )
    }

    /** Whether the document lacks a change. Reads the names and times of the unpacked files. */
    suspend fun hasLocalEdits(): Boolean = work { copy.hasLocalEdits() }

    /**
     * Writes the document now when it lacks a change. Use it before the deck closes, after the edits are in the
     * unpacked deck file. Any other result than [CloseFlushResult.Clean] must hold the close.
     */
    suspend fun writeBackNow(): CloseFlushResult = work {
        val hasEdits = noteLocalEdits()
        checkDocument()
        if (TargetStat.readOrNull(document) == null) reportMissing(atOnce = true)
        val isBlocked = sync is SyncState.Conflict || (sync as? SyncState.WriteFailed)?.failure is WriteFailure.FileMissing
        if ((hasEdits || chosenToReplaceSha256 != null) && !isBlocked) writeBack(replaceableSha256())
        when (val state = sync) {
            is SyncState.Conflict -> CloseFlushResult.HeldConflict(state.info)
            is SyncState.WriteFailed -> CloseFlushResult.HeldWriteFailed(state.failure)
            SyncState.Saved -> CloseFlushResult.Clean
            else -> CloseFlushResult.HeldWriteFailed(WriteFailure.BeforeExchange("${document.fileName} does not have all edits yet."))
        }
    }

    /** Checks the document now instead of at the next poll. */
    suspend fun checkNow(): SyncState = work {
        copy.handOverOlderDecks(::keepDisplacedDeck)
        noteLocalEdits()
        checkDocument(force = true)
        sync
    }

    /**
     * Replaces the changed document with Studio's version. First it copies the changed document to [recoveryDir], and
     * returns that copy. It fails, and replaces nothing, when the copy cannot be made or a newer app wrote the document.
     * When only the write fails, Studio tries it again by itself, as long as the document stays the same.
     */
    suspend fun keepMine(): Result<Path> = resolving {
        try {
            CiacolaDocumentReader.open(document).close()
        } catch (e: CiacolaDocumentException) {
            if (e.reason == Reason.NewerVersion) throw e
        }
        val target = newRecoveryFile("theirs")
        copyFileContents(document, target)
        chosenToReplaceSha256 = sha256OfFile(target)
        isStudioVersionChosen = true
        writeBack(chosenToReplaceSha256)
        check(sync == SyncState.Saved) { "${document.fileName} could not be written." }
        target
    }

    /**
     * Replaces Studio's version with the changed document. First it writes Studio's version to [recoveryDir] as a full
     * document, and returns that copy. When this fails, Studio's version stays.
     */
    suspend fun takeTheirs(): Result<Path> = resolving {
        copy.readDocument().use { incoming ->
            val fingerprint = copy.fingerprint()
            val saved = packToRecovery("studio")
            check(copy.install(incoming, fingerprint, ::keepDisplacedDeck)) { "The deck changed at the same time. Try again." }
            lastStat = null
            noteInSync()
            saved
        }
    }

    private suspend fun resolving(block: () -> Path): Result<Path> = work {
        if (sync !is SyncState.Conflict) return@work Result.failure(IllegalStateException("There is no conflict."))
        try {
            Result.success(block())
        } catch (e: IOException) {
            Result.failure(IOException(documentErrorMessage(document, e), e))
        } catch (e: IllegalStateException) {
            Result.failure(e)
        }
    }

    /**
     * Tries a failed write again. When the document was moved or deleted, it writes a new one in its place and calls
     * [onFileCreated].
     */
    suspend fun retry(onFileCreated: () -> Unit = {}): SyncState = work {
        noteLocalEdits()
        checkDocument(force = true)
        val failure = (sync as? SyncState.WriteFailed)?.failure
        when {
            failure is WriteFailure.FileMissing -> if (!failure.folderMissing) {
                writeBack(expectedSha256 = null)
                if (sync == SyncState.Saved) onFileCreated()
            }
            failure != null || sync == SyncState.Dirty -> writeBack(replaceableSha256())
        }
        sync
    }

    /** Writes Studio's version to [recoveryDir] as a full document. */
    suspend fun saveRecoveryCopy(label: String): Result<Path> = work {
        try {
            Result.success(packToRecovery(label))
        } catch (e: IOException) {
            Result.failure(e)
        }
    }

    private fun packToRecovery(label: String): Path = newRecoveryFile(label).also { pack(it, expectedSha256 = null) }

    private fun newRecoveryFile(label: String): Path {
        Files.createDirectories(recoveryDir)
        storeDeckPath(recoveryDir, document)
        val name = "${clock.wallTimeMillis()}-$label-${UUID.randomUUID().toString().take(8)}"
        return recoveryDir.resolve(name + CiacolaDocumentFormat.EXTENSION)
    }

    private suspend fun <T> work(block: () -> T): T = withContext(options.dispatcher) {
        locked {
            check(!isClosed) { "The document is closed" }
            block()
        }
    }

    private suspend fun <T> locked(block: () -> T): T = try {
        mutex.withLock { block() }
    } finally {
        if (isClosed) releaseWhenIdle()
    }

    /** Stops the background work and lets another Studio open the document. A write that runs now ends first. */
    override fun close() {
        isClosed = true
        job?.cancel()
        releaseWhenIdle()
    }

    private fun releaseWhenIdle() {
        // When it is busy, the running work releases the lock at its end.
        if (!mutex.tryLock()) return
        try {
            copy.close()
        } finally {
            mutex.unlock()
        }
    }
}

/** The unpacked files cannot become a document as they are, so only a change of them helps. */
private class UnusableDeckException(message: String) : IOException(message)
