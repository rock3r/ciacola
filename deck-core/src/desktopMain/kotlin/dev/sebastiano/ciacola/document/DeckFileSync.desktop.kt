package dev.sebastiano.ciacola.document

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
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
 * Crash-safe, conflict-preserving single-writer sync engine for `<deckId>.deck.json`.
 *
 * All disk I/O runs on [ioDispatcher] (a dedicated single-lane IO dispatcher by default) and is
 * serialized through [ioMutex], never overwrites the target without [AtomicFileOps.exchange], preserves
 * displaced files in `.<name>.sync/quarantine/` under conservative dual-clock 10-minute retention,
 * and holds close on unresolved conflict, write failure, or unsaved edits. A failed save is tried
 * again by itself ([FailedSaveRetry]), except when the deck file is missing.
 */
class DeckFileSync(
    targetFile: Path,
    val recoveryRootDir: Path,
    val store: DeckDocumentStore,
    private val fileOps: AtomicFileOps = NativeAtomicFileOps,
    private val clock: SyncClock = SyncClock.System,
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    private val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    private val sweepIntervalMs: Long = DEFAULT_SWEEP_INTERVAL_MS,
    private val retentionMs: Long = DEFAULT_RETENTION_MS,
    specimenRegistry: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
    private val migrations: DeckMigrations = DeckMigrations.Default,
    private val stepHook: suspend (SyncStep) -> Unit = {},
    private val effectsRegistry: BuildEffectRegistry = BuildEffectRegistry.Standard,
    private val assetExists: ((String) -> Boolean)? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    /** When set, the deck opens read-only for this reason, and this sync takes no lock and writes nothing. */
    private val readOnlyReason: String? = null,
) : AutoCloseable {

    /** The deck file on disk. When the caller passes a symbolic link, this is the file it points to. */
    val targetFile: Path = followDeckLink(targetFile)

    // `this.`: in an initializer, the plain name is the constructor parameter, which can be the link.
    val deckDir: Path = this.targetFile.toAbsolutePath().normalize().parent
        ?: error("Deck file must have a parent directory: $targetFile")
    val syncDir: Path = syncFolderOf(deckDir.resolve(this.targetFile.fileName))
    val quarantineDir: Path = syncDir.resolve("quarantine")
    val journalFile: Path = syncDir.resolve("journal")
    val lockFile: Path = syncDir.resolve("lock")
    private val dismissedFile: Path = syncDir.resolve("dismissed")
    private val resolvedConflictsFile: Path = syncDir.resolve("resolved-conflicts")

    private val ioMutex = Mutex()
    private val closed = AtomicBoolean(false)
    private val noticesLock = Any()
    private val dirLock = SyncDirectoryLock(deckDir, syncDir, quarantineDir, lockFile, fileOps)
    private val missingFile = MissingDeckFile(this.targetFile, deckDir, syncDir, dirLock, fileOps, clock)
    private val unfinishedEditConflict = UnfinishedEditConflict(store)

    private var watcherJob: Job? = null

    private var lastObservedStat: TargetStat? = null
    private val syncLog = DeckSyncLog(this.targetFile, store)
    private val failedSave = FailedSaveRetry(store, clock, debounceMs)
    private var inFlight: InFlightSave? = null

    /** Hash of the disk version the author last chose to replace. While [diskHash] equals it, that save is still to do. */
    private var chosenToReplaceHash: String? = null

    /** The state to go back to when the open file, which changed to a newer format, is in a known format again. */
    private var syncBeforeNewerFormat: SyncState? = null

    private val dismissedNames: MutableSet<String> = LinkedHashSet()
    private val resolvedConflictNames: MutableSet<String> = LinkedHashSet()
    private val firstObservedMonoMs: MutableMap<String, Long> = LinkedHashMap()
    private val notices: MutableList<RecoveryNotice> = mutableListOf()

    @Volatile
    private var specimenRegistry: DeckSpecimenRegistry = specimenRegistry

    @Volatile
    var diskHash: String? = null
        private set

    fun updateSpecimens(newSpecimens: DeckSpecimenRegistry) {
        if (specimenRegistry === newSpecimens) return
        specimenRegistry = newSpecimens
        store.configureValidation(specimens = newSpecimens)
    }

    @Volatile
    var externalEditLintWarnings: List<DocumentIssue> = emptyList()
        private set

    /**
     * Counts clean external reloads that changed the document. Each one is an ordinary
     * "External change" entry in the store's undo history, so undo restores Studio's previous
     * version and redo re-applies the disk version. Studio watches this count to show a short,
     * passive cue instead of a banner.
     */
    var externalReloadCount: Long by mutableLongStateOf(0L)
        private set

    private fun publishExternalReload() {
        Snapshot.withMutableSnapshot {
            externalReloadCount++
        }
    }

    val savedRevision: Long
        get() = store.savedRevision

    val recoveryNotices: List<RecoveryNotice>
        get() = synchronized(noticesLock) { notices.toList() }

    val isDirty: Boolean
        get() = store.isDirty

    init {
        if (store.hasDefaultValidationRegistries()) {
            store.configureValidation(
                specimens = specimenRegistry,
                effects = effectsRegistry,
                assetExists = assetExists,
            )
        }
    }

    /**
     * Opens the deck file: checks format version, acquires `.<name>.sync/lock`, probes atomic
     * exchange support, recovers any interrupted transaction, runs an initial sweep, and loads the
     * document into [store] WITHOUT writing to [targetFile].
     */
    suspend fun open(): DeckLoadState = withContext(ioDispatcher) {
        ioMutex.withLock {
            store.markLoading()
            clearNotices()

            val initialBytes = readDeckFileOrMarkInvalid(targetFile, store, fileOps, mayRestore = readOnlyReason == null)
                ?: return@withLock store.load
            val initialHash = SyncFilesHelper.sha256Hex(initialBytes)

            val decoded = decodeBytes(initialBytes)

            when (decoded) {
                is DeckDecodeResult.ReadOnlyNewerFormat -> {
                    diskHash = initialHash
                    store.markReadOnlyNewerFormat(
                        foundVersion = decoded.foundVersion,
                        supportedVersion = decoded.supportedVersion,
                        message = decoded.message,
                    )
                    store.load
                }

                is DeckDecodeResult.Failure -> {
                    diskHash = initialHash
                    store.markLoadInvalid(decoded.errors)
                    store.load
                }

                is DeckDecodeResult.Success -> initializeWritableOrReadOnlyLocked(decoded, initialHash)
            }
        }
    }

    /**
     * Starts the single writer/watcher coroutine on [ioDispatcher] that debounces edits, polls
     * external changes every [pollIntervalMs], and sweeps quarantine every [sweepIntervalMs].
     */
    fun startBackgroundSync(scope: CoroutineScope) {
        if (watcherJob?.isActive == true) return
        watcherJob = scope.launch(ioDispatcher) {
            var lastDirtyRevision = store.savedRevision
            var dirtySinceMonoMs = -1L
            var lastSweepMonoMs = clock.monotonicTimeMillis()

            while (isActive && !closed.get()) {
                delay(pollIntervalMs)
                if (closed.get()) break

                val nowMono = clock.monotonicTimeMillis()
                try {
                    ioMutex.withLock {
                        pollExternalChangesInternal()
                        val isDue = failedSave.isDue(isTargetMissing = Files.notExists(targetFile))
                        if (isDue && !missingFile.isMissingOnlyForAMoment()) retryFailedSaveLocked()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // Reflected in SyncState.
                }

                val curRev = store.revision
                if (!store.isReadOnly && curRev > store.savedRevision && !store.hasOpenTransaction && canStartAutoWrite()) {
                    if (curRev != lastDirtyRevision || dirtySinceMonoMs < 0L) {
                        lastDirtyRevision = curRev
                        dirtySinceMonoMs = nowMono
                        if (store.sync == SyncState.Saved) {
                            store.setSyncState(SyncState.Dirty)
                        }
                    }
                    if (nowMono - dirtySinceMonoMs >= debounceMs) {
                        dirtySinceMonoMs = -1L
                        try {
                            ioMutex.withLock {
                                if (!store.isReadOnly && !store.hasOpenTransaction && canStartAutoWrite() && store.isDirty &&
                                    !missingFile.isMissingOnlyForAMoment()
                                ) {
                                    writeIfDirtyInternal()
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            // Captured into SyncState.WriteFailed.
                        }
                    }
                } else {
                    dirtySinceMonoMs = -1L
                }

                if (nowMono - lastSweepMonoMs >= sweepIntervalMs) {
                    lastSweepMonoMs = nowMono
                    try {
                        ioMutex.withLock { if (!store.isReadOnly) sweepLocked() }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        // Best-effort periodic sweep.
                    }
                }
            }
        }
    }

    /**
     * Explicitly flushes dirty committed edits now, and tries a failed save once more. Never writes when
     * clean, read-only, or blocked, and never creates a missing file.
     */
    suspend fun flushNow(): SyncState = withContext(ioDispatcher) {
        ioMutex.withLock {
            saveNowLocked()
            store.sync
        }
    }

    /** Synchronous close flush, as [flushNow]; holds close if conflict, failure, or unsaved edits remain. */
    suspend fun flushOnClose(): CloseFlushResult = withContext(ioDispatcher) {
        ioMutex.withLock {
            saveNowLocked()
            closeFlushResultOf(store)
        }
    }

    private suspend fun saveNowLocked() {
        if (store.isReadOnly || store.load != DeckLoadState.Loaded) return
        if (store.hasRetryableFailure()) retryFailedSaveLocked() else if (canStartAutoWrite()) writeIfDirtyInternal()
    }

    suspend fun pollExternalChangesNow(): SyncState = withContext(ioDispatcher) {
        ioMutex.withLock {
            pollExternalChangesInternal()
            store.sync
        }
    }

    suspend fun sweepNow() = withContext(ioDispatcher) {
        ioMutex.withLock {
            if (!store.isReadOnly) sweepLocked()
        }
    }

    /**
     * Banner action **Save as New File**: when the deck file was moved or deleted and no save is unfinished,
     * writes the document as a new file in its place and calls [onFileCreated]. Else finishes a failed save.
     */
    suspend fun retryUnresolvedTransaction(onFileCreated: () -> Unit = {}): SyncState = withContext(ioDispatcher) {
        ioMutex.withLock {
            if (store.isReadOnly) return@withLock store.sync
            val targetHash = SyncFilesHelper.readTargetHashOrNull(targetFile)
            if (targetHash == null) {
                val missing = missingFile.failureOrNull()
                if (missing != null && store.sync is SyncState.WriteFailed) {
                    store.setWriteFailed(missing)
                    if (missing is WriteFailure.FileMissing) syncLog.save { createMissingFileLocked(onFileCreated) }
                }
                return@withLock store.sync
            }
            if (store.sync is SyncState.WriteFailed && !restoreSyncFolderLocked()) return@withLock store.sync
            if (!recoverCatchingIo(targetHash, "Failed to recover unresolved transaction", isOnOpen = false)) {
                return@withLock store.sync
            }
            if (!Files.exists(journalFile)) {
                store.reconcileSyncState(clearWriteFailed = true)
            } else {
                store.reconcileSyncState()
            }
            finishChosenReplaceLocked()
            store.sync
        }
    }

    /**
     * Tries a failed save again without the author, so it never creates a missing file. The state stays
     * [SyncState.WriteFailed] during the write, so the banner does not flicker when it fails again.
     */
    private suspend fun retryFailedSaveLocked() {
        // Without a file this is not an attempt, so the next poll looks again. An unfinished save waits for its file.
        val targetHash = SyncFilesHelper.readTargetHashOrNull(targetFile) ?: missingFile.restoredHashOrNull(store) ?: return
        failedSave.noteAttempt()
        if (!restoreSyncFolderLocked()) return
        if (Files.exists(journalFile) || targetHash != diskHash) {
            val isFinished = syncLog.finishInterrupted {
                recoverCatchingIo(targetHash, "Failed to finish an interrupted save", isOnOpen = false)
            }
            if (!isFinished || !canStartAutoWrite()) return
        }
        if (store.isDirty || isChosenReplaceToDo()) {
            writeIfDirtyInternal(forceWrite = true)
        } else {
            store.reconcileSyncState(clearWriteFailed = true)
        }
    }

    private fun isChosenReplaceToDo(): Boolean = chosenToReplaceHash != null && chosenToReplaceHash == diskHash

    /** With no unsaved edits, nothing else would write the version the author chose to keep. */
    private suspend fun finishChosenReplaceLocked() {
        if (store.sync == SyncState.Saved && isChosenReplaceToDo()) writeIfDirtyInternal(forceWrite = true)
    }

    private fun restoreSyncFolderLocked(): Boolean {
        store.setWriteFailed(missingFile.restoreSyncFolder() ?: return true)
        syncLog.failedBeforeSave()
        return false
    }

    private suspend fun createMissingFileLocked(onFileCreated: () -> Unit) {
        val (document, revision) = store.committedSnapshot()
        refusedSave(store, document)?.let { failure ->
            store.setWriteFailed(failure)
            return
        }
        val bytes = CanonicalJson.print(document).toByteArray(StandardCharsets.UTF_8)
        when (val result = missingFile.create(bytes) { stepHook(SyncStep.WriteAfterTmp) }) {
            is MissingDeckFile.CreateResult.Created -> {
                diskHash = SyncFilesHelper.sha256Hex(bytes)
                forgetObservedStat()
                store.markSaved(revision)
                onFileCreated()
                result.syncFailure?.let { store.setWriteFailed(it) }
            }

            // The poll compares the file that appeared, as for any other outside change.
            MissingDeckFile.CreateResult.FileAppeared -> pollExternalChangesInternal()
            is MissingDeckFile.CreateResult.Failed -> store.setWriteFailed(result.failure)
        }
    }

    suspend fun listQuarantineEntries(includeDismissed: Boolean = false): List<QuarantineEntry> = withContext(ioDispatcher) {
        ioMutex.withLock {
            SyncFilesHelper.scanQuarantineEntries(quarantineDir, dismissedNames)
                .filter { includeDismissed || !it.dismissed }
        }
    }

    /** Hides a `.theirs`/`.mine`/`.unknown` entry immediately; never deletes before retention completes. */
    suspend fun dismissQuarantineEntry(fileName: String): Boolean = withContext(ioDispatcher) {
        ioMutex.withLock {
            val target = SyncFilesHelper.scanQuarantineEntries(quarantineDir, dismissedNames)
                .firstOrNull { it.fileName == fileName } ?: return@withLock false
            if (target.kind == QuarantineKind.Base || store.sync.stillNeeds(target.path)) return@withLock false
            dismissedNames.add(fileName)
            SyncFilesHelper.persistDismissedSet(dismissedFile, syncDir, dismissedNames, fileOps)
            try {
                sweepLocked()
            } catch (_: IOException) {
                // Best-effort sweep after dismissal; entry remains hidden immediately.
            }
            true
        }
    }

    /**
     * Conflict action **Keep mine**.
     *
     * For `Unwritten`, first writes a recovery copy of the version on disk and passes its path to
     * [onRecoveryCopy]: the save files that version as `.base`, which the sweep deletes. Throws and
     * keeps the conflict open if that copy cannot be written. For `Overwrote`, the other version is
     * already a `.theirs` file, which stays until the author dismisses it.
     */
    suspend fun keepMine(onRecoveryCopy: (Path) -> Unit = {}): SyncState = withContext(ioDispatcher) {
        ioMutex.withLock {
            val st = store.sync as? SyncState.Conflict ?: return@withLock store.sync
            when (st.info.kind) {
                ConflictKind.Unwritten -> {
                    // An unreadable or newer file is not copied: the save below reports it.
                    val theirs = runCatching { Files.readAllBytes(targetFile) }.getOrNull()
                    if (theirs != null && SyncFilesHelper.sha256Hex(theirs) == st.info.observedTheirsHash) {
                        val copy = SyncFilesHelper.writeRecoveryCopy(
                            recoveryRootDir = recoveryRootDir,
                            targetFile = targetFile,
                            bytes = theirs,
                            label = "theirs-before-keep-mine",
                            clock = clock,
                            fileOps = fileOps,
                        ).getOrThrow()
                        onRecoveryCopy(copy)
                    }
                    // Anchor Step 2 on the observed external hash that opened this banner so
                    // a newer unseen external replacement is caught as a fresh Unwritten conflict
                    // instead of being silently filed as .base.
                    diskHash = st.info.observedTheirsHash
                    chosenToReplaceHash = diskHash
                    store.setSyncState(SyncState.Dirty)
                    writeIfDirtyInternal(forceWrite = true)
                }

                ConflictKind.Overwrote -> {
                    val theirsName = Path.of(st.info.theirsPath).fileName?.toString()
                    if (!theirsName.isNullOrBlank() && resolvedConflictNames.add(theirsName)) {
                        SyncFilesHelper.persistDismissedSet(resolvedConflictsFile, syncDir, resolvedConflictNames, fileOps)
                    }
                    store.reconcileSyncState(clearConflict = true)
                }
            }
            store.sync
        }
    }

    /**
     * Conflict action **Take theirs**:
     * Writes recovery copy of current committed Studio document first; refuses action if that write
     * fails. For `Overwrote`, runs the normal write protocol (no rollback exchange).
     */
    suspend fun takeTheirs(): Result<Path> = withContext(ioDispatcher) {
        ioMutex.withLock {
            val st = store.sync as? SyncState.Conflict
                ?: return@withLock Result.failure(IllegalStateException("No active conflict to resolve."))

            val committedDoc = store.committedSnapshot().first
            val recoveryCopy = SyncFilesHelper.writeRecoveryCopy(
                recoveryRootDir = recoveryRootDir,
                targetFile = targetFile,
                bytes = CanonicalJson.print(committedDoc).toByteArray(StandardCharsets.UTF_8),
                label = "mine-before-take-theirs",
                clock = clock,
                fileOps = fileOps,
            ).getOrElse { return@withLock Result.failure(it) }

            when (st.info.kind) {
                ConflictKind.Unwritten -> {
                    val targetBytes = try {
                        Files.readAllBytes(targetFile)
                    } catch (e: IOException) {
                        return@withLock Result.failure(e)
                    }
                    val decoded = decodeBytes(targetBytes)
                    if (decoded !is DeckDecodeResult.Success) {
                        return@withLock Result.failure(IllegalStateException("Target file is not a valid deck."))
                    }
                    store.applyExternalChange(
                        newDocument = decoded.document,
                        label = "Take theirs",
                        markAsSaved = true,
                        issues = decoded.lintIssues,
                    )
                    externalEditLintWarnings = FragmentProvenance.lintExternalDocumentEdit(committedDoc, decoded.document)
                    diskHash = SyncFilesHelper.sha256Hex(targetBytes)
                    forgetObservedStat()
                    store.setSyncState(SyncState.Saved)
                    Result.success(recoveryCopy)
                }

                ConflictKind.Overwrote -> {
                    val theirsPath = Path.of(st.info.theirsPath)
                    val theirsBytes = try {
                        Files.readAllBytes(theirsPath)
                    } catch (e: IOException) {
                        return@withLock Result.failure(e)
                    }
                    val decoded = decodeBytes(theirsBytes)
                    if (decoded !is DeckDecodeResult.Success) {
                        return@withLock Result.failure(IllegalStateException("Quarantined .theirs file is not a valid deck."))
                    }
                    store.applyExternalChange(
                        newDocument = decoded.document,
                        label = "Take theirs",
                        markAsSaved = false,
                        issues = decoded.lintIssues,
                    )
                    externalEditLintWarnings = FragmentProvenance.lintExternalDocumentEdit(committedDoc, decoded.document)
                    store.setSyncState(SyncState.Dirty)
                    // Normal write protocol: step 2 checks target against diskHash.
                    writeIfDirtyInternal(forceWrite = true)
                    if (store.sync == SyncState.Saved) {
                        val theirsName = theirsPath.fileName?.toString()
                        if (!theirsName.isNullOrBlank() && resolvedConflictNames.add(theirsName)) {
                            SyncFilesHelper.persistDismissedSet(resolvedConflictsFile, syncDir, resolvedConflictNames, fileOps)
                        }
                    }
                    Result.success(recoveryCopy)
                }
            }
        }
    }

    /** Banner action for [SyncState.ExternalInvalid]: copies invalid bytes to recovery first. */
    suspend fun overwriteExternalInvalid(): Result<Path> = withContext(ioDispatcher) {
        ioMutex.withLock {
            if (store.sync !is SyncState.ExternalInvalid) {
                return@withLock Result.failure(IllegalStateException("Not in ExternalInvalid state."))
            }
            val invalidBytes = try {
                Files.readAllBytes(targetFile)
            } catch (e: IOException) {
                return@withLock Result.failure(e)
            }
            if (decodeBytes(invalidBytes) !is DeckDecodeResult.Failure) { // Corrected since the last poll: load it as the poll does.
                applyDecodedExternalTargetLocked(invalidBytes, SyncFilesHelper.sha256Hex(invalidBytes))
                return@withLock Result.failure(IllegalStateException("Not in ExternalInvalid state."))
            }
            val recoveryCopy = SyncFilesHelper.writeRecoveryCopy(
                recoveryRootDir = recoveryRootDir,
                targetFile = targetFile,
                bytes = invalidBytes,
                label = "external-invalid",
                clock = clock,
                fileOps = fileOps,
            ).getOrElse { return@withLock Result.failure(it) }
            diskHash = SyncFilesHelper.sha256Hex(invalidBytes)
            chosenToReplaceHash = diskHash
            store.setSyncState(SyncState.Dirty)
            writeIfDirtyInternal(forceWrite = true)
            Result.success(recoveryCopy)
        }
    }

    suspend fun saveRecoveryCopy(label: String = "manual"): Result<Path> = withContext(ioDispatcher) {
        ioMutex.withLock {
            val committedDoc = store.committedSnapshot().first
            SyncFilesHelper.writeRecoveryCopy(
                recoveryRootDir = recoveryRootDir,
                targetFile = targetFile,
                bytes = CanonicalJson.print(committedDoc).toByteArray(StandardCharsets.UTF_8),
                label = label,
                clock = clock,
                fileOps = fileOps,
            )
        }
    }

    /**
     * Opens the recovery copy [file] while the deck file itself cannot be used. It never writes the
     * deck file: over a damaged one the deck opens as [SyncState.ExternalInvalid], so the author
     * chooses when to overwrite it; over one in a newer format it opens for viewing only. Returns `false`
     * when a deck is already open, or [file] is not a valid deck.
     */
    suspend fun openRecoveryCopy(file: Path): Boolean = withContext(ioDispatcher) {
        ioMutex.withLock {
            val bytes = runCatching { Files.readAllBytes(file) }.getOrNull() ?: return@withLock false
            val copy = decodeBytes(bytes) as? DeckDecodeResult.Success ?: return@withLock false
            when (val load = store.load) {
                is DeckLoadState.Invalid -> {
                    initializeWritableOrReadOnlyLocked(copy, SyncFilesHelper.readTargetHashOrNull(targetFile).orEmpty())
                    store.markAsViewedCopy(file.fileName.toString(), loadBefore = load) // Only when it is read-only.
                    if (!store.isReadOnly) {
                        diskHash = null // The open deck is not the file's version, so the next valid one is loaded.
                        store.setSyncState(SyncState.ExternalInvalid(load.errors, targetFile.toString()))
                    }
                    true
                }

                is DeckLoadState.ReadOnlyNewerFormat -> store.viewRecoveryCopy(copy.document, file.fileName.toString(), copy.lintIssues)

                DeckLoadState.Loading, DeckLoadState.Loaded -> false
            }
        }
    }

    /** The folder where this deck's recovery copies go. It may not exist yet. */
    val recoveryDir: Path get() = SyncFilesHelper.deckRecoveryDir(recoveryRootDir, targetFile)

    fun listRecoveryCopies(): List<Path> = SyncFilesHelper.listRecoveryCopies(recoveryRootDir, targetFile)

    /** `true` once [close] ran. A closed sync never watches the file again. */
    val isClosed: Boolean get() = closed.get()

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        watcherJob?.cancel()
        watcherJob = null
        releaseLock()
    }

    private suspend fun initializeWritableOrReadOnlyLocked(
        decoded: DeckDecodeResult.Success,
        currentHash: String,
    ): DeckLoadState {
        if (readOnlyReason != null) {
            store.loadInitial(decoded.document, readOnlyReason, decoded.lintIssues)
            diskHash = currentHash
            return store.load
        }
        val writable = SyncFilesHelper.acquireLockAndProbeAtomicExchange(
            dirLock = dirLock,
            syncDir = syncDir,
            targetFile = targetFile,
            dismissedFile = dismissedFile,
            resolvedConflictsFile = resolvedConflictsFile,
            dismissedNames = dismissedNames,
            resolvedConflictNames = resolvedConflictNames,
            fileOps = fileOps,
            decoded = decoded,
            store = store,
        )
        if (!writable) {
            diskHash = currentHash
            return store.load
        }

        store.loadInitial(decoded.document, readOnlyReason = null, issues = decoded.lintIssues)
        diskHash = currentHash

        if (recoverCatchingIo(currentHash, "Failed to recover interrupted transaction on open", isOnOpen = true)) {
            try {
                sweepLocked()
            } catch (_: IOException) {
                // Best-effort initial sweep; quarantine stays safe until next sweep.
            }
        }
        return store.load
    }

    private suspend fun recoverCatchingIo(
        targetHash: String,
        context: String,
        isOnOpen: Boolean,
    ): Boolean = try {
        recoverLocked(targetHash, isOnOpen = isOnOpen)
        true
    } catch (e: IOException) {
        val txid = SyncFilesHelper.readJournalOrNull(journalFile)?.txid ?: inFlight?.txid
        val displacedAt = txid?.let { displacedFileOf(it, syncDir, quarantineDir) } ?: syncDir
        store.setCleanUpFailed(displacedAt, context, e)
        false
    }

    private fun canStartAutoWrite(): Boolean = when (store.sync) {
        SyncState.Saved, SyncState.Dirty -> true
        is SyncState.Conflict,
        is SyncState.ExternalInvalid,
        is SyncState.WriteFailed,
        is SyncState.ReadOnly,
        -> false
    }

    private suspend fun writeIfDirtyInternal(forceWrite: Boolean = false) {
        if (!forceWrite && !store.isDirty) return
        failedSave.noteAttempt()
        // Another folder can be at the deck's path now, and another Studio can have the deck open there.
        if (Files.exists(targetFile) && !restoreSyncFolderLocked()) return
        syncLog.save { writeIfDirtyUnlogged() }
    }

    private suspend fun writeIfDirtyUnlogged() {
        // Never start a second save while S/journal exists; recover first.
        if (Files.exists(journalFile)) {
            val targetHash = SyncFilesHelper.readTargetHashOrNull(targetFile) ?: return
            if (!recoverCatchingIo(targetHash, "Failed to finish recovery before write", isOnOpen = false)) return
            if (store.sync is SyncState.Conflict || store.sync is SyncState.WriteFailed) return
        }

        try {
            sweepLocked()
        } catch (e: IOException) {
            store.setWriteFailed(failedBeforeExchange("Quarantine sweep failed before write", e))
            return
        }
        if (store.sync is SyncState.Conflict) return

        val (capturedDoc, capturedRev) = store.committedSnapshot()
        refusedSave(store, capturedDoc)?.let { failure ->
            store.setWriteFailed(failure)
            return
        }

        val serializedBytes = CanonicalJson.print(capturedDoc).toByteArray(StandardCharsets.UTF_8)
        val newHash = SyncFilesHelper.sha256Hex(serializedBytes)
        val baseHash = diskHash ?: run {
            store.setWriteFailed(WriteFailure.BeforeExchange("Sync baseline hash is not initialized."))
            return
        }

        stepHook(SyncStep.WriteBeforeCheck)

        // Step 2: Check target hash against diskHash.
        val actualTargetHash = try {
            SyncFilesHelper.sha256Hex(Files.readAllBytes(targetFile))
        } catch (e: IOException) {
            store.setWriteFailed(missingFile.failureOrNull() ?: failedBeforeExchange("Failed to read target", e))
            return
        }
        if (actualTargetHash != baseHash) {
            store.setSyncState(SyncState.Conflict(unwrittenConflict(targetFile, actualTargetHash, "Target file changed externally before save.")))
            return
        }

        stepHook(SyncStep.WriteAfterCheck)

        val txid = UUID.randomUUID().toString()
        val tmpPath = syncDir.resolve("$txid.tmp")
        val metaPath = quarantineDir.resolve("$txid.meta")
        val metaBytes = SyncMeta(txid = txid, baseHash = baseHash, newHash = newHash).toBytes()
        val journalBytes = SyncJournal(txid = txid).toBytes()

        inFlight = InFlightSave(txid, capturedRev, newHash)

        // Step 3: Write & fsync tmp, meta, journal; sync Q then S.
        try {
            fileOps.writeReplacementAndFsync(tmpPath, serializedBytes, replaced = targetFile)
            stepHook(SyncStep.WriteAfterTmp)

            fileOps.writeFileAndFsync(metaPath, metaBytes)
            stepHook(SyncStep.WriteAfterMeta)

            fileOps.writeFileAndFsync(journalFile, journalBytes)
            fileOps.fsyncDirectory(quarantineDir)
            fileOps.fsyncDirectory(syncDir)
            stepHook(SyncStep.WriteAfterJournal)
        } catch (e: IOException) {
            inFlight = null
            SyncFilesHelper.cleanupBeforeExchange(journalFile, tmpPath, metaPath, syncDir, quarantineDir, fileOps)
            store.setWriteFailed(failedBeforeExchange("Failed preparing save files", e))
            return
        }

        // Step 4: Atomic exchange of S/<txid>.tmp and target; sync D and S.
        val exchangeResult = try {
            fileOps.exchange(tmpPath, targetFile)
        } catch (e: IOException) {
            inFlight = null
            SyncFilesHelper.cleanupBeforeExchange(journalFile, tmpPath, metaPath, syncDir, quarantineDir, fileOps)
            store.setWriteFailed(failedBeforeExchange("Atomic exchange failed", e))
            return
        }
        when (exchangeResult) {
            is AtomicExchangeResult.Success -> {
                try {
                    fileOps.fsyncDirectory(deckDir)
                    fileOps.fsyncDirectory(syncDir)
                } catch (e: IOException) {
                    store.setCleanUpFailed(tmpPath, "Studio's version is installed on disk, but directory sync failed", e)
                    return
                }
            }

            is AtomicExchangeResult.Unsupported -> {
                inFlight = null
                SyncFilesHelper.cleanupBeforeExchange(journalFile, tmpPath, metaPath, syncDir, quarantineDir, fileOps)
                store.setSyncState(SyncState.ReadOnly(exchangeResult.reason))
                return
            }

            is AtomicExchangeResult.Failed -> {
                inFlight = null
                SyncFilesHelper.cleanupBeforeExchange(journalFile, tmpPath, metaPath, syncDir, quarantineDir, fileOps)
                val cause = "errno=${exchangeResult.errno}"
                store.setWriteFailed(missingFile.failureOrNull() ?: WriteFailure.BeforeExchange(exchangeResult.message, technicalCause = cause))
                return
            }
        }

        stepHook(SyncStep.WriteAfterExchange)

        // Step 5: Hash displaced file at S/<txid>.tmp.
        val displacedHash = try {
            SyncFilesHelper.sha256Hex(Files.readAllBytes(tmpPath))
        } catch (e: IOException) {
            store.setCleanUpFailed(tmpPath, "Studio's version is installed, but hashing displaced file failed", e)
            return
        }

        stepHook(SyncStep.WriteAfterHashDisplaced)

        // Step 6: Quarantine displaced file (.base or .theirs); sync S and Q.
        val isExpectedBase = displacedHash == baseHash
        val suffix = if (isExpectedBase) QuarantineKind.Base.suffix else QuarantineKind.Theirs.suffix
        val quarantinedName = "$txid-${clock.wallTimeMillis()}.$suffix"
        val quarantinedPath = quarantineDir.resolve(quarantinedName)

        try {
            fileOps.atomicMove(tmpPath, quarantinedPath)
            fileOps.fsyncDirectory(syncDir)
            fileOps.fsyncDirectory(quarantineDir)
            firstObservedMonoMs[quarantinedName] = clock.monotonicTimeMillis()
        } catch (e: IOException) {
            store.setCleanUpFailed(tmpPath, "Studio's version is installed, but quarantining displaced file failed", e)
            return
        }

        stepHook(SyncStep.WriteAfterQuarantine)

        // Step 7: Delete S/journal; sync S; update diskHash and savedRevision.
        try {
            fileOps.deleteIfExists(journalFile)
            fileOps.fsyncDirectory(syncDir)
        } catch (e: IOException) {
            store.setCleanUpFailed(quarantinedPath, "Studio's version is installed and quarantined, but removing journal failed", e)
            return
        }

        inFlight = null
        diskHash = newHash
        store.markSaved(capturedRev)
        forgetObservedStat()

        stepHook(SyncStep.WriteAfterDeleteJournal)

        // Step 8: If displaced hash != baseHash -> Overwrote conflict.
        if (!isExpectedBase) {
            store.setSyncState(
                SyncState.Conflict(
                    ConflictInfo(
                        kind = ConflictKind.Overwrote,
                        targetPath = targetFile.toString(),
                        theirsPath = quarantinedPath.toString(),
                        theirsHash = displacedHash,
                        txId = txid,
                        reason = "Save displaced an external version not yet seen by Studio.",
                    ),
                ),
            )
        }
    }

    private suspend fun recoverLocked(targetHash: String, isOnOpen: Boolean) {
        missingFile.finishInterruptedSave()
        val journalExists = Files.exists(journalFile)
        val journalTxid = if (journalExists) {
            SyncFilesHelper.readJournalOrNull(journalFile)?.txid
        } else {
            inFlight?.takeIf { !isOnOpen && it.isInstalled(targetHash, syncDir) }?.txid
        }
        var recoveredMeta: SyncMeta? = null

        if (journalTxid != null) {
            val meta = SyncFilesHelper.readMetaOrNull(quarantineDir, journalTxid)
            recoveredMeta = meta
            val tmpPath = syncDir.resolve("$journalTxid.tmp")

            if (Files.exists(tmpPath)) {
                stepHook(SyncStep.RecoveryBeforeRenameTmp)
                val tmpHash = SyncFilesHelper.sha256Hex(Files.readAllBytes(tmpPath))
                val kind = when {
                    meta != null && tmpHash == meta.newHash -> QuarantineKind.Mine
                    meta != null && tmpHash == meta.baseHash -> QuarantineKind.Base
                    else -> QuarantineKind.Theirs
                }
                val qName = "$journalTxid-${clock.wallTimeMillis()}.${kind.suffix}"
                val qPath = quarantineDir.resolve(qName)
                // Always RENAME, never copy+delete, preserving inode for retained FDs (ABA safety).
                fileOps.atomicMove(tmpPath, qPath)
                fileOps.fsyncDirectory(syncDir)
                fileOps.fsyncDirectory(quarantineDir)
                firstObservedMonoMs[qName] = clock.monotonicTimeMillis()
                stepHook(SyncStep.RecoveryAfterRenameTmp)
            }

            fileOps.deleteIfExists(journalFile)
            fileOps.fsyncDirectory(syncDir)
            stepHook(SyncStep.RecoveryAfterDeleteJournal)

            inFlight?.takeIf { it.txid == journalTxid }?.let { own ->
                if (!isOnOpen && meta != null && targetHash == meta.newHash) store.markSaved(own.revision)
                inFlight = null
            }

            rebuildStatusForTxid(journalTxid, meta, targetHash)
        }

        SyncFilesHelper.recoverStrayAndTornJournalFiles(
            syncDir, quarantineDir, journalFile, targetFile, targetHash, journalExists, journalTxid, isOnOpen,
            dismissedNames, resolvedConflictNames, firstObservedMonoMs, clock, fileOps, store, ::addNotice,
        )

        if (isOnOpen) {
            diskHash = targetHash
            store.reconcileSyncState(clearWriteFailed = true)
        } else {
            val targetMatchesRecoveredNew = recoveredMeta != null && targetHash == recoveredMeta.newHash
            if (targetMatchesRecoveredNew) {
                diskHash = targetHash
                forgetObservedStat()
                store.reconcileSyncState(clearWriteFailed = true)
            } else {
                // In-session recovery MUST NOT adopt an unseen external target as diskHash or
                // mark a stale in-memory document as Saved without reloading targetFile.
                if (targetHash != diskHash && store.sync !is SyncState.Conflict) {
                    val bytes = runCatching { Files.readAllBytes(targetFile) }.getOrNull()
                    if (bytes != null) {
                        applyDecodedExternalTargetLocked(bytes, SyncFilesHelper.sha256Hex(bytes))
                        forgetObservedStat()
                    } else if (store.isDirty || store.hasOpenTransaction) {
                        val reason = "Target file changed externally while recovering an interrupted save."
                        store.setSyncState(SyncState.Conflict(unwrittenConflict(targetFile, targetHash, reason)))
                    }
                } else {
                    store.reconcileSyncState(clearWriteFailed = true)
                }
            }
        }
    }

    private fun rebuildStatusForTxid(txid: String, meta: SyncMeta?, targetHash: String) =
        SyncFilesHelper.rebuildStatusForTxid(
            txid = txid,
            meta = meta,
            targetHash = targetHash,
            targetFile = targetFile,
            quarantineDir = quarantineDir,
            dismissedNames = dismissedNames,
            resolvedConflictNames = resolvedConflictNames,
            store = store,
            onNotice = ::addNotice,
        )

    private suspend fun sweepLocked() = SyncFilesHelper.sweepQuarantine(
        targetFile = targetFile,
        syncDir = syncDir,
        quarantineDir = quarantineDir,
        journalFile = journalFile,
        dismissedFile = dismissedFile,
        dismissedNames = dismissedNames,
        resolvedConflictsFile = resolvedConflictsFile,
        resolvedConflictNames = resolvedConflictNames,
        firstObservedMonoMs = firstObservedMonoMs,
        retentionMs = retentionMs,
        clock = clock,
        fileOps = fileOps,
        store = store,
        stepHook = stepHook,
        onNotice = ::addNotice,
    )

    private suspend fun pollExternalChangesInternal() {
        if (unfinishedEditConflict.clearAfterCancel()) forgetObservedStat()
        // Never overwrite/clear an active Conflict or WriteFailed banner, or race an active journal.
        // Only the failure of a missing file ends here: when the file is back.
        val failure = (store.sync as? SyncState.WriteFailed)?.failure
        val wasMissing = failure is WriteFailure.FileMissing
        // A deck that never opened has no save that runs. Loading it finishes the one that the journal is about.
        val hasUnfinishedSave = store.load !is DeckLoadState.Invalid && Files.exists(journalFile)
        if (store.sync is SyncState.Conflict || (!wasMissing && (failure != null || hasUnfinishedSave))) return
        if (store.load is DeckLoadState.Loading) return
        if (!Files.exists(targetFile)) {
            // The next poll loads it.
            if (store.load is DeckLoadState.Invalid && readOnlyReason == null) restoreDeckFile(targetFile, fileOps, waitMs = 0L)
            // An invalid file that is gone cannot be overwritten, only made again. For a missing one, the folder can go or be back.
            val isInvalidGone = store.sync is SyncState.ExternalInvalid && !missingFile.isMissingOnlyForAMoment()
            if (store.load == DeckLoadState.Loaded && (wasMissing || isInvalidGone)) {
                missingFile.failureOrNull()?.let { store.setWriteFailed(it) }
            }
            return
        }
        missingFile.markPresent()
        if (hasUnfinishedSave) return retryFailedSaveLocked() // The folder is back with an unfinished save.
        val stat = TargetStat.readOrNull(targetFile) ?: return

        val isUnusable = store.sync is SyncState.ExternalInvalid || store.load is DeckLoadState.Invalid
        if (stat == lastObservedStat && !isUnusable && !wasMissing) return

        val bytes = try {
            Files.readAllBytes(targetFile)
        } catch (_: IOException) {
            return
        }
        lastObservedStat = stat
        val currentHash = SyncFilesHelper.sha256Hex(bytes)
        if (wasMissing) {
            if (!restoreSyncFolderLocked()) return
            store.reconcileSyncState(clearWriteFailed = true)
        }

        if (currentHash == diskHash && !isUnusable && syncBeforeNewerFormat == null) {
            if (wasMissing) finishChosenReplaceLocked()
            return
        }
        applyDecodedExternalTargetLocked(bytes, currentHash)
    }

    private suspend fun applyDecodedExternalTargetLocked(bytes: ByteArray, currentHash: String) =
        syncLog.reload(currentHash) { applyDecodedExternalUnlogged(bytes, currentHash) }

    private suspend fun applyDecodedExternalUnlogged(bytes: ByteArray, currentHash: String): DeckDecodeResult {
        val decoded = decodeBytes(bytes)

        if (store.load is DeckLoadState.Invalid || store.load is DeckLoadState.ReadOnlyNewerFormat) {
            when (decoded) {
                is DeckDecodeResult.Success -> initializeWritableOrReadOnlyLocked(decoded, currentHash)
                is DeckDecodeResult.ReadOnlyNewerFormat -> {
                    diskHash = currentHash
                    store.markReadOnlyNewerFormat(decoded.foundVersion, decoded.supportedVersion, decoded.message)
                }

                is DeckDecodeResult.Failure -> store.markLoadInvalid(decoded.errors)
            }
            return decoded
        }

        when (decoded) {
            is DeckDecodeResult.Failure -> {
                if (store.sync !is SyncState.ReadOnly) {
                    store.setSyncState(SyncState.ExternalInvalid(decoded.errors, targetFile.toString()))
                }
            }

            is DeckDecodeResult.ReadOnlyNewerFormat -> {
                if (syncBeforeNewerFormat == null) syncBeforeNewerFormat = store.sync as? SyncState.ReadOnly ?: SyncState.Dirty
                store.setSyncState(SyncState.ReadOnly(decoded.message))
            }

            is DeckDecodeResult.Success -> {
                syncBeforeNewerFormat?.let {
                    syncBeforeNewerFormat = null
                    store.setSyncState(it) // When it is writable again, the code below settles the state.
                }
                if (currentHash == diskHash) {
                    store.reconcileSyncState(clearWriteFailed = true, clearExternalInvalid = true)
                    return decoded
                }
                stepHook(SyncStep.PollBeforeApplyExternal)
                val previousDoc = store.applyExternalChangeIfClean(
                    newDocument = decoded.document,
                    conflictOnDirty = unwrittenConflict(targetFile, currentHash, "Deck file changed externally while Studio has unsaved edits."),
                    label = "External change",
                    issues = decoded.lintIssues,
                )
                if (previousDoc == null) unfinishedEditConflict.note()
                if (previousDoc != null) {
                    externalEditLintWarnings = FragmentProvenance.lintExternalDocumentEdit(previousDoc, decoded.document)
                    diskHash = currentHash
                    if (previousDoc != decoded.document) publishExternalReload()
                }
            }
        }
        return decoded
    }

    private fun decodeBytes(bytes: ByteArray): DeckDecodeResult =
        decodeDeckBytes(bytes, specimenRegistry, effectsRegistry, migrations, assetExists)

    private fun releaseLock() = dirLock.release()

    private fun addNotice(notice: RecoveryNotice) {
        synchronized(noticesLock) { notices += notice }
    }

    private fun clearNotices() {
        synchronized(noticesLock) { notices.clear() }
    }

    /**
     * Makes the next poll read the file again. A stat taken here could belong to an outside edit made
     * since the bytes were read or written, and the poll would then never look at that edit.
     */
    private fun forgetObservedStat() {
        lastObservedStat = null
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS: Long = 350L
        const val DEFAULT_POLL_INTERVAL_MS: Long = 500L
        const val DEFAULT_SWEEP_INTERVAL_MS: Long = 60_000L
        const val DEFAULT_RETENTION_MS: Long = 10L * 60L * 1_000L

        fun sha256Hex(bytes: ByteArray): String = SyncFilesHelper.sha256Hex(bytes)
    }
}
