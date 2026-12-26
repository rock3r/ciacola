package dev.sebastiano.ciacola.inspector.sync

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.sebastiano.ciacola.document.CloseFlushResult
import dev.sebastiano.ciacola.document.ConflictKind
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.QuarantineEntry
import dev.sebastiano.ciacola.document.QuarantineKind
import dev.sebastiano.ciacola.document.RecoveryNotice
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.WriteFailure
import dev.sebastiano.ciacola.document.isSharedRecoveryCopy
import java.nio.file.Files
import java.nio.file.Path
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

enum class RecoverySource(val label: String) {
    Quarantine("Quarantine"),
    AppDataRecovery("App-Data Recovery"),

    /** From the folder that older versions used for every deck with this file name. */
    SharedAppDataRecovery("App-Data Recovery, maybe from another deck with this file name"),
}

@Immutable
data class RecoveryCopyEntry(
    val id: String,
    val label: String,
    val path: Path,
    val source: RecoverySource,
    val modifiedMillis: Long,
    val quarantineEntry: QuarantineEntry? = null,
) {
    val canDismiss: Boolean
        get() = quarantineEntry != null && quarantineEntry.kind != QuarantineKind.Base
}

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
 */
@Stable
class DocumentSyncController(
    val store: DeckDocumentStore,
    val fileSync: DeckFileSync,
    /** Opens a recovery copy over the open deck. Returns `false` when the copy is not a deck Studio can open. */
    private val onOpenRecoveryFile: (Path) -> Boolean = { true },
    ownerContext: CoroutineContext = Dispatchers.Main,
) : AutoCloseable {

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
    var recoveryPickerOpen: Boolean by mutableStateOf(false)
        private set

    var recoveryEntries: List<RecoveryCopyEntry> by mutableStateOf(emptyList())
        private set

    var closeGuard: CloseGuardState by mutableStateOf(CloseGuardState.Idle)
        private set

    var statusNotice: SyncStatusNotice? by mutableStateOf(null)
        private set

    val statusMessage: String?
        get() = statusNotice?.message

    var isBusy: Boolean by mutableStateOf(false)
        private set

    val syncState: SyncState
        get() = store.sync

    /**
     * Counts clean external reloads. A reload is a normal undo step, so the window shows only a
     * short passive cue for it ([ExternalReloadShimmerState]) and Undo restores Studio's version.
     */
    val externalReloadCount: Long
        get() = fileSync.externalReloadCount

    val recoveryNotices: List<RecoveryNotice>
        get() = fileSync.recoveryNotices

    val shouldShowStickyBanner: Boolean
        get() = when (store.sync) {
            SyncState.Saved, SyncState.Dirty -> false
            is SyncState.Conflict,
            is SyncState.ExternalInvalid,
            is SyncState.WriteFailed,
            is SyncState.ReadOnly,
            -> true
        }

    fun clearStatusMessage() {
        statusNotice = null
    }

    internal fun setStatusNotice(message: String, severity: SyncStatusSeverity) {
        statusNotice = SyncStatusNotice(message = message, severity = severity)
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
        isBusy = true
        statusNotice = null
        return try {
            var recoveryPath: Path? = null
            val result = fileSync.keepMine(onRecoveryCopy = { recoveryPath = it })
            recoveryPath?.takeIf { result == SyncState.Saved }?.let { path ->
                setStatusNotice(
                    "Kept the Studio version. External version saved to ${path.fileName}.",
                    SyncStatusSeverity.Success,
                )
            }
            refreshRecoveryEntries()
            result
        } catch (t: Throwable) {
            setStatusNotice(
                "Keep Studio Version failed: ${t.message ?: t::class.simpleName}",
                SyncStatusSeverity.Error,
            )
            store.sync
        } finally {
            isBusy = false
        }
    }

    /**
     * Resolves an active conflict with **Reload from Disk** (`Unwritten`) or **Load External Version**
     * (`Overwrote`).
     *
     * [DeckFileSync.takeTheirs] writes a recovery copy of Studio's current document first and
     * refuses the action (keeping the conflict open) if writing that recovery copy fails.
     */
    suspend fun takeTheirs(): Result<Path> {
        isBusy = true
        statusNotice = null
        val actionLabel = when ((store.sync as? SyncState.Conflict)?.info?.kind) {
            ConflictKind.Overwrote -> "Load External Version"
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
                setStatusNotice(
                    "$actionLabel failed: ${err.message ?: err::class.simpleName}",
                    SyncStatusSeverity.Error,
                )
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
                // The write itself can still fail: then the banner says so, and nothing was overwritten.
                if (store.sync is SyncState.WriteFailed) return@onSuccess
                setStatusNotice(
                    "Overwrote invalid disk file. Invalid bytes saved to ${recoveryPath.fileName}.",
                    SyncStatusSeverity.Success,
                )
            }.onFailure { err ->
                setStatusNotice(
                    "Overwrite with Studio\u2019s Version failed: ${err.message ?: err::class.simpleName}",
                    SyncStatusSeverity.Error,
                )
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
            setStatusNotice(
                "Retry failed: ${t.message ?: t::class.simpleName}",
                SyncStatusSeverity.Error,
            )
            store.sync
        } finally {
            isBusy = false
        }
    }

    private fun retryFailedMessage(failure: WriteFailure): String = when {
        failure is WriteFailure.FileMissing && failure.folderMissing ->
            "Studio cannot save, because this folder is missing: ${fileSync.deckDir}. Put it back, then choose Retry."

        // Only the old file can finish that save, so Studio does not write a new one.
        Files.exists(fileSync.journalFile) && Files.notExists(fileSync.targetFile) ->
            "The last save did not finish, and the deck file was moved or deleted. Put the file back, then choose Retry."

        failure is WriteFailure.AfterExchange -> "Studio still cannot clean up the previous copy of the deck file."
        else -> "Studio still cannot save the deck file."
    }

    /**
     * Polls disk immediately (useful after the user fixes an externally invalid file).
     */
    suspend fun pollNow(): SyncState {
        isBusy = true
        return try {
            fileSync.pollExternalChangesNow()
        } finally {
            isBusy = false
        }
    }

    /**
     * Lists recoverable copies from BOTH `quarantine/` beside the deck AND the app-data recovery
     * directory (`…/ciacola/recovery/<file name>-<path hash>/`), newest first. The copies in the older
     * `<file name>/` folder are listed too, as [RecoverySource.SharedAppDataRecovery].
     */
    suspend fun refreshRecoveryEntries(includeDismissedQuarantine: Boolean = false): List<RecoveryCopyEntry> {
        val quarantined = fileSync.listQuarantineEntries(includeDismissed = includeDismissedQuarantine)
            .map { q ->
                val modified = runCatching { Files.getLastModifiedTime(q.path).toMillis() }
                    .getOrDefault(q.quarantinedAtMillis)
                RecoveryCopyEntry(
                    id = "quarantine:${q.fileName}",
                    label = "${q.kind.name} (${q.fileName})",
                    path = q.path,
                    source = RecoverySource.Quarantine,
                    modifiedMillis = modified,
                    quarantineEntry = q,
                )
            }
        val appData = fileSync.listRecoveryCopies().map { path ->
            val modified = runCatching { Files.getLastModifiedTime(path).toMillis() }.getOrDefault(0L)
            val shared = isSharedRecoveryCopy(path, fileSync.recoveryRootDir, fileSync.targetFile)
            RecoveryCopyEntry(
                id = if (shared) "recovery-shared:${path.fileName}" else "recovery:${path.fileName}",
                label = path.fileName.toString(),
                path = path,
                source = if (shared) RecoverySource.SharedAppDataRecovery else RecoverySource.AppDataRecovery,
                modifiedMillis = modified,
                quarantineEntry = null,
            )
        }
        val combined = (quarantined + appData).sortedByDescending { it.modifiedMillis }
        recoveryEntries = combined
        return combined
    }

    suspend fun openRecoveryPicker() {
        refreshRecoveryEntries()
        recoveryPickerOpen = true
    }

    fun closeRecoveryPicker() {
        recoveryPickerOpen = false
    }

    /**
     * Opens [entry] as the deck. With a deck open, the copy becomes an undoable edit of it. When the
     * deck file could not be opened there is no deck to edit, so the copy opens in its place
     * ([DeckFileSync.openRecoveryCopy]) in this controller's own scope; the returned job ends then.
     * When the copy cannot be opened, the status notice says so.
     */
    fun openRecoveryEntry(entry: RecoveryCopyEntry): Job? {
        if (store.load != DeckLoadState.Loaded) {
            return ownScope.launch { reportRecoveryOpened(entry, fileSync.openRecoveryCopy(entry.path)) }
        }
        reportRecoveryOpened(entry, onOpenRecoveryFile(entry.path))
        return null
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
            val result = fileSync.flushOnClose()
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
            val saved = fileSync.saveRecoveryCopy(label = "close-recovery")
            saved.onSuccess {
                refreshRecoveryEntries()
                closeGuard = CloseGuardState.Idle
                onAllowClose()
            }.onFailure { err ->
                closeGuard = current.copy(
                    errorMessage = "Could not save recovery copy: ${err.message ?: err::class.simpleName}",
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
