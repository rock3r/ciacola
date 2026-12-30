package dev.sebastiano.ciacola.inspector.sync

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import dev.sebastiano.ciacola.document.CLOSE_RECOVERY_LABEL
import dev.sebastiano.ciacola.document.CiacolaDocumentCopy
import dev.sebastiano.ciacola.document.CiacolaDocumentSync
import dev.sebastiano.ciacola.document.CloseFlushResult
import dev.sebastiano.ciacola.document.ConflictKind
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.OtherPathRecoveryCopy
import dev.sebastiano.ciacola.document.QuarantineEntry
import dev.sebastiano.ciacola.document.QuarantineKind
import dev.sebastiano.ciacola.document.RecoveryNotice
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.WriteFailure
import dev.sebastiano.ciacola.document.isCopyOfUnsavedEdits
import dev.sebastiano.ciacola.document.isSharedRecoveryCopy
import dev.sebastiano.ciacola.document.recoveryCopiesOfOtherPaths
import dev.sebastiano.ciacola.document.recoveryCopiesWithUnsavedEdits
import dev.sebastiano.ciacola.document.rememberSeenCopies
import dev.sebastiano.ciacola.document.stillNeeds
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class RecoverySource(val label: String) {
    Quarantine("Copy next to the deck"),
    AppDataRecovery("Recovery copy"),

    /** From the folder that older versions used for every deck with this file name. */
    SharedAppDataRecovery("Recovery copy, maybe from another deck with this file name"),

    /** Of a deck file with the same deck id and another path: the deck before it was renamed or moved, or a duplicate. */
    OtherPathAppDataRecovery("Recovery copy, from another file name or folder"),
}

@Immutable
data class RecoveryCopyEntry(
    val id: String,
    val label: String,
    val path: Path,
    val source: RecoverySource,
    val modifiedMillis: Long,
    val quarantineEntry: QuarantineEntry? = null,
    /** The deck file that the copy was made for, when it is not the file of the open deck. */
    val madeFor: String? = null,
) {
    val canDismiss: Boolean
        get() = quarantineEntry != null && quarantineEntry.kind != QuarantineKind.Base
}

private const val UNSAVED_READ_ONLY_EDITS_NOTICE =
    "The deck is read-only and has edits that are not saved, so Studio did not open the copy. Close the deck to keep these edits in a recovery copy."

@Immutable
enum class SyncStatusSeverity {
    Info,
    Success,
    Error,
}

@Immutable
data class SyncStatusNotice(
    val message: String,
    val severity: SyncStatusSeverity,
    /** A copy that Studio made. The banner offers to show it in the file manager. */
    val savedCopy: Path? = null,
)

@Immutable
sealed interface CloseGuardState {
    data object Idle : CloseGuardState

    @Immutable
    data class Confirming(
        val flushResult: CloseFlushResult,
        val errorMessage: String? = null,
    ) : CloseGuardState
}

/**
 * Stateful Studio sync/conflict/recovery/close-guard controller binding [DeckDocumentStore] and
 * [DeckFileSync] to the sticky status banner, recovery copy picker, and close confirmation dialog.
 *
 * The actions that the sticky banner, the recovery picker, the close guard and the load-state gate
 * start ([startKeepMine], [startTakeTheirs], [startOverwriteExternalInvalid], [startRetryWrite],
 * [startPollNow], [startOpenRecoveryPicker], [startDismissQuarantineEntry],
 * [startSaveRecoveryCopyAndClose]) run in a scope that this controller owns, on [ownerContext].
 * They keep running when the UI that started them leaves composition, and [close] cancels them.
 *
 * For a deck from a `.ciacola` document, [fileSync] keeps the unpacked deck file, and [documentCopy] is the
 * document. Then [syncState] and the actions cover both, and everything shown to the user names the document.
 */
@Stable
class DocumentSyncController(
    val store: DeckDocumentStore,
    val fileSync: DeckFileSync,
    /** Opens a recovery copy over the open deck. Returns `false` when the copy is not a deck Studio can open. */
    private val onOpenRecoveryFile: (Path) -> Boolean = { true },
    ownerContext: CoroutineContext = Dispatchers.Main,
    val documentCopy: CiacolaDocumentCopy? = null,
) : AutoCloseable {
    /** Writes the document, or `null` for a loose deck file and for a document that is only viewed. */
    val documentSync: CiacolaDocumentSync? = documentCopy as? CiacolaDocumentSync

    /** The file that the user opened: the document, or the deck file itself. */
    val deckFile: Path = documentCopy?.document ?: fileSync.targetFile

    // Owns the actions that the sync UI starts, so they outlive the UI's composition. [close]
    // cancels it.
    private val ownScope: CoroutineScope = CoroutineScope(SupervisorJob() + ownerContext)

    /** Starts [keepMine] in this controller's own scope. */
    fun startKeepMine(): Job = ownScope.launch { keepMine() }

    /** Starts [takeTheirs] in this controller's own scope. */
    fun startTakeTheirs(): Job = ownScope.launch { takeTheirs() }

    /** Starts [overwriteExternalInvalid] in this controller's own scope. */
    fun startOverwriteExternalInvalid(): Job = ownScope.launch { overwriteExternalInvalid() }

    /** Starts [retryWrite] in this controller's own scope. */
    fun startRetryWrite(): Job = ownScope.launch { retryWrite() }

    /** Starts [pollNow] in this controller's own scope. */
    fun startPollNow(): Job = ownScope.launch { pollNow() }

    /** Starts [openRecoveryPicker] in this controller's own scope. */
    fun startOpenRecoveryPicker(): Job = ownScope.launch { openRecoveryPicker() }

    /** Starts [dismissQuarantineEntry] for [entry] in this controller's own scope. */
    fun startDismissQuarantineEntry(entry: RecoveryCopyEntry): Job =
        ownScope.launch { dismissQuarantineEntry(entry) }

    /** Starts [saveRecoveryCopyAndClose] in this controller's own scope. */
    fun startSaveRecoveryCopyAndClose(onAllowClose: () -> Unit): Job =
        ownScope.launch { saveRecoveryCopyAndClose(onAllowClose) }

    /** Cancels every action that this controller started in its own scope. */
    override fun close() {
        ownScope.cancel()
    }

    /** Runs when the author chose a recovery copy, before it opens. Studio then stops a deck that still loads. */
    var onRecoveryCopyChosen: () -> Unit = {}

    var recoveryPickerOpen: Boolean by mutableStateOf(false)
        private set

    var recoveryEntries: List<RecoveryCopyEntry> by mutableStateOf(emptyList())
        private set

    /** Recovery copies with edits that the deck file does not have. A notice offers them until the author opens or dismisses one. */
    var copiesWithUnsavedEdits: List<Path> by mutableStateOf(emptyList())
        private set

    var closeGuard: CloseGuardState by mutableStateOf(CloseGuardState.Idle)
        private set

    var statusNotice: SyncStatusNotice? by mutableStateOf(null)
        private set

    val statusMessage: String?
        get() = statusNotice?.message

    var isBusy: Boolean by mutableStateOf(false)
        private set

    /** The state of the deck file. While that is fine, it is the state of the document. */
    val syncState: SyncState
        get() {
            val own = store.sync
            val ofDocument = documentSync?.sync ?: return own
            val isOwnFine = own == SyncState.Saved || own == SyncState.Dirty
            return if (isOwnFine && ofDocument != SyncState.Saved) ofDocument else own
        }

    /** The document with the problem that [syncState] shows, or `null` when the problem is of the deck file. */
    private val documentInTrouble: CiacolaDocumentSync?
        get() = documentSync?.takeIf { (it.sync is SyncState.Conflict || it.sync is SyncState.WriteFailed) && it.sync == syncState }

    /** Whether the missing deck file is the one that Studio unpacked from a document, not a file of the user. */
    internal val areStudioFilesMissing: Boolean
        get() = documentCopy != null && (store.sync as? SyncState.WriteFailed)?.failure is WriteFailure.FileMissing

    /** The document to copy when the deck cannot be saved: with images and fonts, and only when no edit is missing in it. */
    private val documentToCopy: CiacolaDocumentSync?
        get() = documentSync?.takeIf { store.sync == SyncState.Saved && !store.isDirty }

    /** Where [saveRecoveryCopyAndClose] puts its copy. */
    val closeRecoveryDir: Path
        get() = documentToCopy?.recoveryDir ?: fileSync.recoveryDir

    /**
     * Counts clean external reloads. A reload is a normal undo step, so the window shows only a
     * short passive cue for it ([ExternalReloadShimmerState]) and Undo restores Studio's version.
     */
    val externalReloadCount: Long
        get() = fileSync.externalReloadCount

    val recoveryNotices: List<RecoveryNotice>
        get() = fileSync.recoveryNotices

    val shouldShowStickyBanner: Boolean
        get() = when (syncState) {
            SyncState.Saved, SyncState.Dirty -> false
            is SyncState.Conflict,
            is SyncState.ExternalInvalid,
            is SyncState.WriteFailed,
            is SyncState.ReadOnly,
            -> true
        }

    /** Looks for [copiesWithUnsavedEdits], once the deck is open. */
    suspend fun findCopiesWithUnsavedEdits() {
        copiesWithUnsavedEdits = withContext(Dispatchers.IO) { fileSync.recoveryCopiesWithUnsavedEdits() }
    }

    fun clearStatusMessage() {
        statusNotice = null
    }

    internal fun setStatusNotice(message: String, severity: SyncStatusSeverity, savedCopy: Path? = null) {
        statusNotice = SyncStatusNotice(message, severity, savedCopy)
    }

    private fun setFailureNotice(action: String, error: Throwable) {
        logFailure(action, error)
        setStatusNotice("$action failed: ${fileActionFailureReason(error)}", SyncStatusSeverity.Error)
    }

    /** The cause for the log. The message of a file error is a path and a reason; another one could quote the deck. */
    private fun logFailure(action: String, error: Throwable) {
        val cause = if (error is FileSystemException) error.toString() else error::class.qualifiedName
        CiacolaLoggers.Deck.warn("{} failed: {}", action, cause)
    }

    internal fun setBusyForTest(busy: Boolean) {
        isBusy = busy
    }

    internal fun showCloseGuardForTest(state: CloseGuardState.Confirming) {
        closeGuard = state
    }

    /**
     * Resolves an active conflict with **Keep Studio Version**.
     *
     * When the other version is still in the deck file, [DeckFileSync.keepMine] writes a recovery
     * copy of it first and refuses the action (keeping the conflict open) if that write fails.
     */
    suspend fun keepMine(): SyncState {
        documentInTrouble?.let { return keepStudioDocument(it) }
        isBusy = true
        statusNotice = null
        return try {
            var recoveryPath: Path? = null
            val result = fileSync.keepMine(onRecoveryCopy = { recoveryPath = it })
            recoveryPath?.takeIf { result == SyncState.Saved }?.let { path ->
                setStatusNotice(
                    "Kept the Studio version. Saved the other version to ${path.fileName}. " +
                        "To open it, choose File ▸ ${StudioActions.OpenRecoveryCopy.title}",
                    SyncStatusSeverity.Success,
                )
            }
            refreshRecoveryEntries()
            result
        } catch (t: Throwable) {
            setFailureNotice("Keep Studio Version", t)
            store.sync
        } finally {
            isBusy = false
        }
    }

    /**
     * Resolves an active conflict with **Reload from Disk** (`Unwritten`) or **Load Other Version**
     * (`Overwrote`).
     *
     * [DeckFileSync.takeTheirs] writes a recovery copy of Studio's current document first and
     * refuses the action (keeping the conflict open) if writing that recovery copy fails.
     */
    suspend fun takeTheirs(): Result<Path> {
        documentInTrouble?.let { return loadChangedDocument(it) }
        isBusy = true
        statusNotice = null
        val actionLabel = when ((store.sync as? SyncState.Conflict)?.info?.kind) {
            ConflictKind.Overwrote -> "Load Other Version"
            ConflictKind.Unwritten, null -> "Reload from Disk"
        }
        return try {
            val result = fileSync.takeTheirs()
            result.onSuccess { recoveryPath ->
                setStatusNotice(
                    "Loaded external version. Previous Studio copy saved to ${recoveryPath.fileName}.",
                    SyncStatusSeverity.Success,
                )
            }.onFailure { err ->
                setFailureNotice(actionLabel, err)
            }
            refreshRecoveryEntries()
            result
        } finally {
            isBusy = false
        }
    }

    /**
     * Resolves [SyncState.ExternalInvalid] by saving the invalid on-disk bytes to recovery first
     * and writing Studio's in-memory valid document.
     */
    suspend fun overwriteExternalInvalid(): Result<Path> {
        isBusy = true
        statusNotice = null
        return try {
            val result = fileSync.overwriteExternalInvalid()
            result.onSuccess { recoveryPath ->
                // The write itself can still fail, or meet a newer version from another app: then the banner says so.
                if (store.sync is SyncState.WriteFailed || store.sync is SyncState.Conflict) return@onSuccess
                setStatusNotice(
                    "Studio replaced the deck file with its own version. The file with errors is now the recovery copy ${recoveryPath.fileName}.",
                    SyncStatusSeverity.Success,
                )
            }.onFailure { err ->
                setFailureNotice("Overwrite with Studio\u2019s Version", err)
            }
            refreshRecoveryEntries()
            result
        } finally {
            isBusy = false
        }
    }

    /**
     * Retries an unresolved write transaction or failed flush. When the deck file was moved or deleted,
     * saves the deck as a new file in its place. A notice says what happened when the save still fails.
     */
    suspend fun retryWrite(): SyncState {
        documentInTrouble?.let { return retryDocument(it) }
        isBusy = true
        statusNotice = null
        return try {
            var fileCreated = false
            fileSync.retryUnresolvedTransaction(onFileCreated = { fileCreated = true })
            val after = if (store.sync == SyncState.Dirty && store.isDirty) {
                fileSync.flushNow()
            } else {
                store.sync
            }
            if (fileCreated) {
                setStatusNotice(
                    "Saved your edits as a new “${fileSync.targetFile.fileName}”. A file that you renamed or moved does not have them.",
                    SyncStatusSeverity.Success,
                )
            } else if (after is SyncState.WriteFailed) {
                setStatusNotice(retryFailedMessage(after.failure), SyncStatusSeverity.Error)
            }
            refreshRecoveryEntries()
            after
        } catch (t: Throwable) {
            logFailure("Save", t)
            setStatusNotice("Studio still cannot save the deck file. ${fileActionFailureReason(t)}", SyncStatusSeverity.Error)
            store.sync
        } finally {
            isBusy = false
        }
    }

    private suspend fun keepStudioDocument(document: CiacolaDocumentSync): SyncState = onDocument {
        val copy = if (saveDeckFileFirst()) document.keepMine() else return@onDocument syncState
        copy.onSuccess { path ->
            setStatusNotice(
                "Kept the Studio version. Saved the other version to the recovery folder.",
                SyncStatusSeverity.Success,
                savedCopy = path,
            )
        }.onFailure { setFailureNotice("Keep Studio Version", it) }
        syncState
    }

    private suspend fun loadChangedDocument(document: CiacolaDocumentSync): Result<Path> = onDocument {
        if (!saveDeckFileFirst()) return@onDocument Result.failure(IllegalStateException("The deck file is not saved."))
        document.takeTheirs().onSuccess { path ->
            fileSync.pollExternalChangesNow()
            setStatusNotice(
                "Loaded external version. Previous Studio copy saved to the recovery folder.",
                SyncStatusSeverity.Success,
                savedCopy = path,
            )
        }.onFailure { setFailureNotice("Reload from Disk", it) }
    }

    private suspend fun retryDocument(document: CiacolaDocumentSync): SyncState = onDocument {
        if (!saveDeckFileFirst()) return@onDocument syncState
        var fileCreated = false
        val failure = (document.retry(onFileCreated = { fileCreated = true }) as? SyncState.WriteFailed)?.failure
        when {
            fileCreated -> setStatusNotice(
                "Saved your edits as a new “${deckFile.fileName}”. A file that you renamed or moved does not have them.",
                SyncStatusSeverity.Success,
            )
            failure is WriteFailure.FileMissing && failure.folderMissing -> setStatusNotice(
                "Studio cannot save, because this folder is missing: ${deckFile.parent}. Put the folder back first.",
                SyncStatusSeverity.Error,
            )
            failure != null -> setStatusNotice(
                withReason("Studio still cannot save the deck file.", saveFailureReason(failure)),
                SyncStatusSeverity.Error,
            )
        }
        syncState
    }

    /** The document is made from the deck file, so an edit must be in that file first. */
    private suspend fun saveDeckFileFirst(): Boolean {
        fileSync.flushNow()
        val isSaved = !store.isDirty && store.sync == SyncState.Saved
        if (!isSaved) setStatusNotice("Studio could not save your latest edits, so it changed nothing.", SyncStatusSeverity.Error)
        return isSaved
    }

    private suspend fun <T> onDocument(work: suspend () -> T): T {
        isBusy = true
        statusNotice = null
        return try {
            work()
        } finally {
            isBusy = false
        }
    }

    private fun retryFailedMessage(failure: WriteFailure): String = when {
        // The missing file is Studio's own unpacked one, which means nothing to the user.
        documentCopy != null && failure is WriteFailure.FileMissing ->
            "Studio still cannot save, because its own files for “${deckFile.fileName}” are missing. Close the deck to keep your edits in a recovery copy."

        failure is WriteFailure.FileMissing && failure.folderMissing ->
            "Studio cannot save, because this folder is missing: ${fileSync.deckDir}. Put the folder back first."

        // Only the old file can finish that save, so Studio does not write a new one.
        Files.exists(fileSync.journalFile) && Files.notExists(fileSync.targetFile) ->
            "The last save did not finish, and the deck file was moved or deleted. Put the file back, so that Studio can finish the save."

        failure is WriteFailure.AfterExchange -> "Studio still cannot clean up the previous copy of the deck file."
        else -> withReason("Studio still cannot save the deck file.", saveFailureReason(failure))
    }

    /**
     * Polls disk immediately (useful after the user fixes an externally invalid file).
     */
    suspend fun pollNow(): SyncState {
        isBusy = true
        return try {
            fileSync.pollExternalChangesNow()
            documentSync?.checkNow()
            syncState
        } finally {
            isBusy = false
        }
    }

    /**
     * Lists recoverable copies from BOTH `quarantine/` beside the deck AND the app-data recovery
     * directory (`…/ciacola/recovery/<file name>-<path hash>/`), newest first. The copies in the older
     * `<file name>/` folder are listed too, as [RecoverySource.SharedAppDataRecovery]. After them come the
     * copies that have this deck's id and were made for another path, newest first
     * ([RecoverySource.OtherPathAppDataRecovery]).
     */
    suspend fun refreshRecoveryEntries(includeDismissedQuarantine: Boolean = false): List<RecoveryCopyEntry> {
        val quarantined = fileSync.listQuarantineEntries(includeDismissed = includeDismissedQuarantine)
        val combined = withContext(Dispatchers.IO) {
            val own = quarantined.map(::quarantineEntryOf) + fileSync.listRecoveryCopies().map(::appDataEntryOf)
            val ofOtherPaths = fileSync.recoveryCopiesOfOtherPaths().map(::otherPathEntryOf)
            own.sortedByDescending { it.modifiedMillis } + ofOtherPaths.sortedByDescending { it.modifiedMillis }
        }
        recoveryEntries = combined
        return combined
    }

    private fun quarantineEntryOf(entry: QuarantineEntry) = RecoveryCopyEntry(
        id = "quarantine:${entry.fileName}",
        label = "${keptVersionName(entry.kind)} (${entry.fileName})",
        path = entry.path,
        source = RecoverySource.Quarantine,
        modifiedMillis = modifiedMillis(entry.path, orElse = entry.quarantinedAtMillis),
        quarantineEntry = entry,
    )

    private fun appDataEntryOf(copy: Path): RecoveryCopyEntry {
        val shared = isSharedRecoveryCopy(copy, fileSync.recoveryRootDir, fileSync.targetFile)
        return RecoveryCopyEntry(
            id = if (shared) "recovery-shared:${copy.fileName}" else "recovery:${copy.fileName}",
            label = copy.fileName.toString(),
            path = copy,
            source = if (shared) RecoverySource.SharedAppDataRecovery else RecoverySource.AppDataRecovery,
            modifiedMillis = modifiedMillis(copy, orElse = 0L),
        )
    }

    private fun otherPathEntryOf(copy: OtherPathRecoveryCopy) = RecoveryCopyEntry(
        id = "recovery-other:${copy.file}",
        label = copy.file.fileName.toString(),
        path = copy.file,
        source = RecoverySource.OtherPathAppDataRecovery,
        modifiedMillis = modifiedMillis(copy.file, orElse = 0L),
        madeFor = listOfNotNull(copy.deckFileName, copy.deckFolder).joinToString(" in "),
    )

    private fun modifiedMillis(file: Path, orElse: Long): Long =
        runCatching { Files.getLastModifiedTime(file).toMillis() }.getOrDefault(orElse)

    suspend fun openRecoveryPicker() {
        refreshRecoveryEntries()
        recoveryPickerOpen = true
    }

    fun closeRecoveryPicker() {
        recoveryPickerOpen = false
    }

    /**
     * Opens [entry] as the deck. With a deck open, the copy becomes an undoable edit of it. In a
     * read-only deck it opens for viewing only ([DeckDocumentStore.viewRecoveryCopy]). When the
     * deck file could not be opened there is no deck to edit, so the copy opens in its place
     * ([DeckFileSync.openRecoveryCopy]) in this controller's own scope. The returned job, if any, ends
     * when all work for the copy is done. When the copy cannot be opened, the status notice says so.
     */
    fun openRecoveryEntry(entry: RecoveryCopyEntry): Job? {
        onRecoveryCopyChosen()
        if (store.load != DeckLoadState.Loaded) {
            return ownScope.launch {
                val opened = fileSync.openRecoveryCopy(entry.path)
                reportRecoveryOpened(entry, opened)
                if (opened) startRememberSeen(entry.path)?.join()
            }
        }
        if (store.isReadOnly && store.isDirty) {
            setStatusNotice(UNSAVED_READ_ONLY_EDITS_NOTICE, SyncStatusSeverity.Error)
            recoveryOpenFailure = statusNotice
            return null
        }
        val opened = onOpenRecoveryFile(entry.path)
        reportRecoveryOpened(entry, opened)
        return if (opened) startRememberSeen(entry.path) else null
    }

    /** Hides the notice of [copiesWithUnsavedEdits] for good. The copies stay in the recovery picker. */
    fun dismissCopiesWithUnsavedEdits(): Job {
        val copies = copiesWithUnsavedEdits
        copiesWithUnsavedEdits = emptyList()
        return ownScope.launch(Dispatchers.IO) { fileSync.rememberSeenCopies(copies) }
    }

    /** The author has opened [copy], so no notice offers it again. */
    private fun startRememberSeen(copy: Path): Job? = when {
        copy in copiesWithUnsavedEdits -> dismissCopiesWithUnsavedEdits()
        fileSync.isCopyOfUnsavedEdits(copy) -> ownScope.launch(Dispatchers.IO) { fileSync.rememberSeenCopies(listOf(copy)) }
        else -> null
    }

    // The notice of the last copy that did not open. Opening another copy clears it, and no other notice.
    private var recoveryOpenFailure: SyncStatusNotice? = null

    private fun reportRecoveryOpened(entry: RecoveryCopyEntry, opened: Boolean) {
        if (opened) {
            if (statusNotice === recoveryOpenFailure) clearStatusMessage()
            recoveryOpenFailure = null
            return
        }
        setStatusNotice(
            "Could not open the recovery copy “${entry.path.fileName}”. It may be damaged, or made by a newer Studio.",
            SyncStatusSeverity.Error,
        )
        recoveryOpenFailure = statusNotice
    }

    /** Whether the open banner still needs the file of [entry], so that the author cannot dismiss it now. */
    fun isNeededByBanner(entry: RecoveryCopyEntry): Boolean =
        entry.quarantineEntry?.let { store.sync.stillNeeds(it.path) } == true

    /** Shows the deck file again in a read-only deck that shows a recovery copy. */
    fun showDeckFile() {
        store.endCopyView()
    }

    /** Removes [entry] from the list. Returns `false` for a file that the open banner still needs. */
    suspend fun dismissQuarantineEntry(entry: RecoveryCopyEntry): Boolean {
        val q = entry.quarantineEntry ?: return false
        val ok = fileSync.dismissQuarantineEntry(q.fileName)
        refreshRecoveryEntries()
        return ok
    }

    /**
     * Synchronous close/switch flush.
     *
     * Invokes [onAllowClose] ONLY when the flush ends in [CloseFlushResult.Clean]. If an
     * unresolved conflict, write failure, or external invalid file remains, holds close and opens
     * [CloseGuardState.Confirming] (*Save a recovery copy and close* / *Cancel*).
     */
    suspend fun requestClose(onAllowClose: () -> Unit): CloseFlushResult {
        isBusy = true
        return try {
            // First the deck file, then the document that is made from it.
            val result = fileSync.flushOnClose().let { own ->
                if (own == CloseFlushResult.Clean) documentSync?.writeBackNow() ?: own else own
            }
            when (result) {
                CloseFlushResult.Clean -> {
                    closeGuard = CloseGuardState.Idle
                    onAllowClose()
                }

                is CloseFlushResult.HeldConflict,
                is CloseFlushResult.HeldWriteFailed,
                is CloseFlushResult.HeldExternalInvalid,
                -> {
                    closeGuard = CloseGuardState.Confirming(flushResult = result)
                }
            }
            result
        } finally {
            isBusy = false
        }
    }

    /**
     * Action **Save a recovery copy and close** from the close-hold dialog.
     * Refuses to close if writing the recovery copy fails.
     */
    suspend fun saveRecoveryCopyAndClose(onAllowClose: () -> Unit): Result<Path> {
        val current = closeGuard as? CloseGuardState.Confirming
            ?: return Result.failure(IllegalStateException("Close guard is not active."))
        isBusy = true
        return try {
            val saved = documentToCopy?.saveRecoveryCopy(CLOSE_RECOVERY_LABEL)?.takeIf { it.isSuccess }
                ?: fileSync.saveRecoveryCopy(label = CLOSE_RECOVERY_LABEL)
            saved.onSuccess {
                refreshRecoveryEntries()
                closeGuard = CloseGuardState.Idle
                onAllowClose()
            }.onFailure { err ->
                logFailure("Save Recovery Copy and Close", err)
                closeGuard = current.copy(
                    errorMessage = "Studio could not save the recovery copy. ${fileActionFailureReason(err)}",
                )
            }
            saved
        } finally {
            isBusy = false
        }
    }

    /** Action **Cancel** from the close-hold dialog. Keeps window open. */
    fun cancelCloseGuard() {
        closeGuard = CloseGuardState.Idle
    }
}
