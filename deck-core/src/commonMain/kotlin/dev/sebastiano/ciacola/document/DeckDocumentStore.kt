package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot

internal expect fun <T> withDocumentLock(lock: Any, block: () -> T): T

/** Writes one app-log line for an edit the store refused, naming only its error codes (never slide text). */
internal expect fun logRejectedEdit(errors: List<DocumentIssue>)

/**
 * First-load lifecycle state for a deck document.
 */
@Immutable
sealed interface DeckLoadState {
    data object Loading : DeckLoadState
    data object Loaded : DeckLoadState
    data class Invalid(val errors: List<DocumentIssue>) : DeckLoadState
    data class ReadOnlyNewerFormat(
        val foundVersion: Int,
        val supportedVersion: Int,
        val message: String,
    ) : DeckLoadState
}

enum class ConflictKind {
    /** Target changed before Studio wrote (step 2 or watcher while dirty). Target holds theirs. */
    Unwritten,

    /** Studio's exchange displaced an unseen version (step 5 or sweep). Target holds Studio's version. */
    Overwrote,
}

@Immutable
data class ConflictInfo(
    val kind: ConflictKind,
    val targetPath: String,
    val theirsPath: String,
    val theirsHash: String,
    val txId: String? = null,
    val reason: String,
) {
    /** Hash of the external version observed when this conflict was recorded. */
    val observedTheirsHash: String
        get() = theirsHash
}

@Immutable
sealed interface WriteFailure {
    /** What failed. It can quote the deck, so it never goes to the log. */
    val message: String

    /** The deck file does not have the edits. */
    @Immutable
    data class BeforeExchange(
        override val message: String,
        /** The next attempt can only work after a change, such as an edit that repairs the deck. */
        val waitsForChange: Boolean = false,
        /** The error and what the operating system said, for the log. It never quotes the deck. */
        val technicalCause: String? = null,
    ) : WriteFailure

    /** The save is in the deck file, but it is not finished: its previous copy is still at [displacedAt]. */
    @Immutable
    data class AfterExchange(
        val displacedAt: String,
        override val message: String,
        /** The deck file was moved or deleted since. Studio finishes the save when the file is back. */
        val isFileMissing: Boolean = false,
        /** The error and what the operating system said, for the log. It never quotes the deck. */
        val technicalCause: String? = null,
    ) : WriteFailure

    /**
     * The deck file is not at its path any more: it was renamed, moved or deleted, or its folder was
     * ([folderMissing]). It ends when the file is back, or when the author creates it again from the banner.
     * Studio tries the other failures again by itself, but never this one.
     */
    @Immutable
    data class FileMissing(val folderMissing: Boolean) : WriteFailure {
        override val message: String
            get() = if (folderMissing) "The folder of the deck file was moved or deleted." else "The deck file was moved or deleted."
    }
}

/**
 * Persistence and synchronization status of a [DeckDocumentStore].
 */
@Immutable
sealed interface SyncState {
    data object Saved : SyncState
    data object Dirty : SyncState
    data class Conflict(val info: ConflictInfo) : SyncState
    data class ExternalInvalid(
        val errors: List<DocumentIssue>,
        val targetPath: String,
    ) : SyncState
    data class WriteFailed(val failure: WriteFailure) : SyncState
    data class ReadOnly(val reason: String) : SyncState
}

@Immutable
data class HistoryEntry(
    val label: String,
    val document: DeckDocument,
    /** Set by [DeckDocumentStore.edit] with a merge key: later edits with the same key join this entry. */
    val mergeKey: Any? = null,
    /** The [DeckDocumentStore.revision] this entry's edit produced, so a merge knows nothing came after it. */
    val revisionAfter: Long = -1L,
    /** Where the edit was made, so Undo and Redo can show it; `null` for an outside change. */
    val target: HistoryTarget? = null,
)

/**
 * Where an undoable edit was made: the slide and Build Step on stage, and the selected elements,
 * when the edit started. It holds ids and a number only, never slide text.
 */
@Immutable
data class HistoryTarget(
    val slideId: String?,
    val beat: Int,
    val nodeIds: Set<String>,
)

/**
 * Explicit gesture transaction against [DeckDocumentStore].
 *
 * Every [update] call applies `transform` to the immutable snapshot captured at [DeckDocumentStore.begin],
 * never accumulating drift across pointer moves. [commit] records at most one history entry.
 */
interface EditTransaction {
    val label: String
    val isActive: Boolean
    fun update(transform: (DeckDocument) -> DeckDocument)
    fun commit(): Boolean
    fun cancel()
}

/**
 * Single authoritative in-memory store for a `<deckId>.deck.json` document.
 *
 * Owns:
 * - Separate [committedDocument] (at [revision]) and live [EditTransaction] preview exposed
 *   together via [document] for stage rendering, while [committedSnapshot] guarantees persistence
 *   never serializes an uncommitted transaction preview.
 * - Single-gesture [EditTransaction] lifecycle (`begin` / `update` / `commit` / `cancel`) that
 *   rejects structural `LoadError` mutations.
 * - Unified 200-step undo/redo history across Element, Motion, and Theme edits.
 */
@Stable
class DeckDocumentStore(
    initialDocument: DeckDocument = DeckDocument(id = ""),
    initialLoad: DeckLoadState = DeckLoadState.Loading,
    initialSync: SyncState = SyncState.Saved,
    validator: ((DeckDocument) -> List<DocumentIssue>)? = null,
    private val maxHistorySize: Int = DEFAULT_MAX_HISTORY,
    specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
    effects: BuildEffectRegistry = BuildEffectRegistry.Standard,
    assetExists: ((String) -> Boolean)? = null,
) {
    private val stateLock = Any()
    private val incrementalValidator = IncrementalDeckValidator()
    private val explicitValidator: ((DeckDocument) -> List<DocumentIssue>)? = validator
    private var validationSpecimens: DeckSpecimenRegistry = specimens
    private var validationEffects: BuildEffectRegistry = effects
    private var validationAssetExists: ((String) -> Boolean)? = assetExists

    var load: DeckLoadState by mutableStateOf(initialLoad)
        private set

    private var committedDocumentState: DeckDocument by mutableStateOf(initialDocument)
    private var previewDocumentState: DeckDocument? by mutableStateOf(null)

    /** Live document for stage/UI preview: shows active transaction preview when open, else [committedDocument]. */
    val document: DeckDocument
        get() = previewDocumentState ?: committedDocumentState

    /** Latest committed document (never reflects an uncommitted transaction preview). */
    val committedDocument: DeckDocument
        get() = committedDocumentState

    var sync: SyncState by mutableStateOf(initialSync)
        private set

    var lintIssues: List<DocumentIssue> by mutableStateOf(emptyList())
        private set

    /**
     * The load errors of the last edit the store refused, because its result would not load. Studio
     * shows them in a banner until the next accepted edit, undo or redo, or [dismissRejectedEdit].
     */
    var lastRejectedEditErrors: List<DocumentIssue> by mutableStateOf(emptyList())
        private set

    /** The label of the edit that produced [lastRejectedEditErrors], or `null` when there is none. */
    var lastRejectedEditLabel: String? by mutableStateOf(null)
        private set

    /** Counts refused edits, so a second identical refusal still reads as a new one. */
    var rejectedEditCount: Long by mutableLongStateOf(0L)
        private set

    var revision: Long by mutableLongStateOf(0L)
        private set

    var savedRevision: Long by mutableLongStateOf(0L)
        private set

    /** The [revision] that the latest external change produced, or -1 when no external change landed since the last load. */
    var externalChangeRevision: Long by mutableLongStateOf(-1L)
        private set

    /** The recovery copy that this read-only deck shows instead of its file, or `null`. */
    var viewedCopy: ViewedRecoveryCopy? by mutableStateOf(null)
        private set

    private var committedPair: Pair<DeckDocument, Long> = initialDocument to 0L
    private val undoStack = ArrayDeque<HistoryEntry>()
    private val redoStack = ArrayDeque<HistoryEntry>()

    // Snapshot state, so composition that reads [hasOpenTransaction] (such as a keyboard binding that
    // cancels the gesture) updates when a gesture starts or ends.
    private var activeTransaction: ActiveEditTransaction? by mutableStateOf(null)

    var canUndo: Boolean by mutableStateOf(false)
        private set

    var canRedo: Boolean by mutableStateOf(false)
        private set

    /**
     * The label of the change that [undo] would undo, or `null` when there is nothing to undo. An open
     * gesture counts: undo cancels it. Menus show it through [HistoryActionNames.undoTitle].
     */
    var undoLabel: String? by mutableStateOf(null)
        private set

    /** The label of the change that [redo] would redo, or `null` when there is nothing to redo. */
    var redoLabel: String? by mutableStateOf(null)
        private set

    val isReadOnly: Boolean
        get() = sync is SyncState.ReadOnly

    val hasOpenTransaction: Boolean
        get() = withDocumentLock(stateLock) { activeTransaction != null }

    val isDirty: Boolean
        get() = revision > savedRevision

    /**
     * Atomically captures the latest committed `(document, revision)` pair, never returning an
     * uncommitted transaction preview. Safe to call from background I/O threads.
     */
    fun committedSnapshot(): Pair<DeckDocument, Long> = withDocumentLock(stateLock) {
        committedPair
    }

    /**
     * Configures the registries used for post-edit validation when no custom validator lambda was
     * supplied to the constructor, and re-validates the committed document when loaded.
     */
    fun configureValidation(
        specimens: DeckSpecimenRegistry = validationSpecimens,
        effects: BuildEffectRegistry = validationEffects,
        assetExists: ((String) -> Boolean)? = validationAssetExists,
    ) {
        val docToRevalidate = withDocumentLock(stateLock) {
            val changed = validationSpecimens !== specimens ||
                validationEffects !== effects ||
                validationAssetExists !== assetExists
            validationSpecimens = specimens
            validationEffects = effects
            validationAssetExists = assetExists
            if (changed && explicitValidator == null && load == DeckLoadState.Loaded) {
                committedDocumentState
            } else {
                null
            }
        }
        if (docToRevalidate != null) {
            val updatedIssues = validateDocument(docToRevalidate)
            mutateState {
                if (committedDocumentState === docToRevalidate &&
                    load == DeckLoadState.Loaded &&
                    validationSpecimens === specimens &&
                    validationEffects === effects &&
                    validationAssetExists === assetExists
                ) {
                    lintIssues = updatedIssues
                }
            }
        }
    }

    internal fun hasDefaultValidationRegistries(): Boolean = withDocumentLock(stateLock) {
        explicitValidator == null &&
            validationSpecimens === DeckSpecimenRegistry.Empty &&
            validationEffects === BuildEffectRegistry.Standard &&
            validationAssetExists == null
    }

    internal fun validateDocument(doc: DeckDocument): List<DocumentIssue> {
        val custom = explicitValidator
        if (custom != null) return custom(doc)
        val (specimens, effects, assets) = withDocumentLock(stateLock) {
            Triple(validationSpecimens, validationEffects, validationAssetExists)
        }
        return incrementalValidator.validate(
            document = doc,
            specimens = specimens,
            effects = effects,
            assetExists = assets,
        )
    }

    internal fun lastValidationStatsForTesting(): IncrementalValidationStats =
        incrementalValidator.lastStatsForTesting()

    /**
     * Atomically applies [transform] as one undoable edit (`begin` + `update` + `commit`).
     * Returns `false` if the store is read-only, not loaded, already inside an open transaction,
     * or if the resulting document introduces any structural [IssueSeverity.LoadError].
     */
    fun edit(label: String = "Edit", transform: (DeckDocument) -> DeckDocument): Boolean = edit(label, null, transform)

    /**
     * [edit] with a [mergeKey]. A non-null key joins this edit to the previous one when that edit had
     * the same key and nothing changed the document since: one undo then restores the document from
     * before the first of them. Keyboard nudges use it, so a burst of arrow presses is one undo step. An edit
     * without a key takes the one of the [EditBurst] it is made in.
     */
    fun edit(label: String, mergeKey: Any?, transform: (DeckDocument) -> DeckDocument): Boolean =
        edit(label, mergeKey, target = null, transform)

    /**
     * [edit] made at [target], for a change that is saved after the stage moved on. `null` takes the
     * place from [historyTargetProvider].
     */
    fun edit(label: String, mergeKey: Any?, target: HistoryTarget?, transform: (DeckDocument) -> DeckDocument): Boolean {
        val tx = beginTransaction(label, mergeKey, target) ?: return false
        return try {
            tx.update(transform)
            tx.commit()
        } catch (t: Throwable) {
            tx.cancel()
            throw t
        }
    }

    /** Clears [lastRejectedEditErrors], when the author dismisses the banner that shows them. */
    fun dismissRejectedEdit() {
        mutateState {
            lastRejectedEditErrors = emptyList()
            lastRejectedEditLabel = null
        }
    }

    /**
     * Runs on the UI thread before every [edit] and [begin], outside the state lock. The Studio sets
     * it to save an open stage text session first, so that session's open transaction does not refuse
     * the new edit, and the typed text becomes its own undo step. A re-entrant call is skipped.
     */
    var beforeEdit: (() -> Unit)? = null

    /**
     * Runs on the UI thread when an edit or gesture starts, outside the state lock. The Studio sets it
     * to report where the edit is made; the undo step keeps that [HistoryTarget].
     */
    var historyTargetProvider: (() -> HistoryTarget?)? = null

    /**
     * Runs after each committed change of the document: an edit, an undo, a redo, or an outside change
     * (`external`). A cancelled or refused edit never gets here. It runs under the state lock, so that
     * the changes come in order: only hand the two documents on. [loadInitial] is not a change.
     */
    var onDocumentCommitted: ((before: DeckDocument, after: DeckDocument, external: Boolean) -> Unit)? = null

    /**
     * Runs when an outside change replaces the document, before anyone sees the new one. The element inspector
     * sets it to keep an open edit on its Build Step. It runs under the state lock and off the UI
     * thread, so it must not write snapshot state.
     */
    var onExternalChange: ((before: DeckDocument, after: DeckDocument) -> Unit)? = null

    /** Where the edit that [undo] would undo was made, or `null` when unknown. */
    val undoTarget: HistoryTarget?
        get() = withDocumentLock(stateLock) { undoStack.lastOrNull()?.target }

    /** Where the edit that [redo] would redo was made, or `null` when unknown. */
    val redoTarget: HistoryTarget?
        get() = withDocumentLock(stateLock) { redoStack.lastOrNull()?.target }
    private var runningBeforeEdit = false

    private fun runBeforeEdit() {
        val hook = beforeEdit ?: return
        if (runningBeforeEdit) return
        runningBeforeEdit = true
        try {
            hook()
        } finally {
            runningBeforeEdit = false
        }
    }

    /**
     * Starts an explicit gesture transaction.
     * Returns `null` when read-only, not loaded, or when another transaction is already open.
     * A non-null [mergeKey] joins it to the previous edit with the same key, as in [edit].
     */
    fun begin(label: String, mergeKey: Any? = null): EditTransaction? = beginTransaction(label, mergeKey)

    private fun beginTransaction(label: String, mergeKey: Any?, target: HistoryTarget? = null): EditTransaction? {
        val key = mergeKey ?: EditBurst.currentKey
        // What the hook saves, such as text typed on the stage, is an edit of its own.
        EditBurst.join(null) { runBeforeEdit() }
        return openTransaction(label, key, target ?: historyTargetProvider?.invoke())
    }

    private fun openTransaction(label: String, mergeKey: Any?, target: HistoryTarget?): EditTransaction? = mutateState {
        if (load != DeckLoadState.Loaded || isReadOnly || activeTransaction != null) {
            return@mutateState null
        }
        val tx = ActiveEditTransaction(label = label, snapshotAtBegin = committedDocumentState, mergeKey = mergeKey, target = target)
        activeTransaction = tx
        refreshHistoryFlags()
        tx
    }

    /**
     * Cancels any open gesture transaction, restoring the exact `snapshotAtBegin` document.
     */
    fun cancelActiveTransaction() {
        val tx = withDocumentLock(stateLock) { activeTransaction }
        tx?.cancel()
    }

    /**
     * Alias for [cancelActiveTransaction] for close/switch callers.
     */
    fun cancelOpenTransaction() {
        cancelActiveTransaction()
    }

    /**
     * Undoes the most recent committed edit, or cancels an open transaction if one is active.
     */
    fun undo() {
        val openTx = withDocumentLock(stateLock) { activeTransaction }
        if (openTx != null) {
            openTx.cancel()
            return
        }
        val previous = withDocumentLock(stateLock) {
            if (isReadOnly || undoStack.isEmpty()) null else undoStack.last()
        } ?: return
        val issues = validateDocument(previous.document)
        mutateState {
            if (activeTransaction != null || isReadOnly || undoStack.isEmpty()) return@mutateState
            val popped = undoStack.removeLast()
            val before = committedDocumentState
            pushCapped(redoStack, HistoryEntry(popped.label, before, target = popped.target))
            committedDocumentState = popped.document
            previewDocumentState = null
            lintIssues = issues
            lastRejectedEditErrors = emptyList()
            lastRejectedEditLabel = null
            revision++
            committedPair = committedDocumentState to revision
            updateDirtySyncAfterCommit()
            refreshHistoryFlags()
            onDocumentCommitted?.invoke(before, popped.document, false)
        }
    }

    /**
     * Re-applies the most recently undone edit.
     */
    fun redo() {
        val next = withDocumentLock(stateLock) {
            if (isReadOnly || activeTransaction != null || redoStack.isEmpty()) null else redoStack.last()
        } ?: return
        val issues = validateDocument(next.document)
        mutateState {
            if (isReadOnly || activeTransaction != null || redoStack.isEmpty()) return@mutateState
            val popped = redoStack.removeLast()
            val before = committedDocumentState
            pushCapped(undoStack, HistoryEntry(popped.label, before, target = popped.target))
            committedDocumentState = popped.document
            previewDocumentState = null
            lintIssues = issues
            lastRejectedEditErrors = emptyList()
            lastRejectedEditLabel = null
            revision++
            committedPair = committedDocumentState to revision
            updateDirtySyncAfterCommit()
            refreshHistoryFlags()
            onDocumentCommitted?.invoke(before, popped.document, false)
        }
    }

    /**
     * Loads a valid initial document (clears history and resets revision).
     */
    fun loadInitial(
        doc: DeckDocument,
        readOnlyReason: String? = null,
        issues: List<DocumentIssue>? = null,
    ) {
        incrementalValidator.clear()
        val resolvedIssues = issues ?: validateDocument(doc)
        mutateState {
            invalidateActiveTransactionLocked()
            undoStack.clear()
            redoStack.clear()
            committedDocumentState = doc
            previewDocumentState = null
            lintIssues = resolvedIssues
            lastRejectedEditErrors = emptyList()
            lastRejectedEditLabel = null
            load = DeckLoadState.Loaded
            revision = 0L
            savedRevision = 0L
            committedPair = doc to 0L
            externalChangeRevision = -1L
            viewedCopy = null
            sync = if (readOnlyReason != null) SyncState.ReadOnly(readOnlyReason) else SyncState.Saved
            refreshHistoryFlags()
        }
    }

    /**
     * Shows [copy], the recovery copy [fileName], in a read-only deck. It is not an edit: there is
     * nothing to save and nothing to undo. [endCopyView] shows the deck file again, and so does the
     * next change of the file. Returns `false`, and changes nothing, when the deck is not read-only, or
     * has edits that are not saved.
     */
    fun viewRecoveryCopy(copy: DeckDocument, fileName: String, issues: List<DocumentIssue>): Boolean = mutateState {
        if (!isReadOnly || isDirty || load == DeckLoadState.Loading) return@mutateState false
        val view = viewedCopy ?: ViewedRecoveryCopy(fileName, load, committedDocumentState, lintIssues)
        invalidateActiveTransactionLocked()
        showWithoutEditLocked(copy, issues)
        load = DeckLoadState.Loaded
        viewedCopy = ViewedRecoveryCopy(fileName, view.loadBefore, view.documentBefore, view.lintIssuesBefore)
        true
    }

    /**
     * Records that the loaded document of this read-only deck is the recovery copy [fileName], opened
     * because the deck file had the state [loadBefore].
     */
    fun markAsViewedCopy(fileName: String, loadBefore: DeckLoadState) {
        mutateState {
            if (isReadOnly) viewedCopy = ViewedRecoveryCopy(fileName, loadBefore, committedDocumentState, lintIssues)
        }
    }

    /** Ends [viewRecoveryCopy]: shows the version of the deck file that Studio loaded last. */
    fun endCopyView() {
        mutateState { endCopyViewLocked() }
    }

    private fun endCopyViewLocked() {
        val view = viewedCopy ?: return
        viewedCopy = null
        showWithoutEditLocked(view.documentBefore, view.lintIssuesBefore)
        load = view.loadBefore
    }

    /** Listeners of [onDocumentCommitted] follow edits of the deck, and this is none. */
    private fun showWithoutEditLocked(document: DeckDocument, issues: List<DocumentIssue>) {
        committedDocumentState = document
        lintIssues = issues
        revision++
        savedRevision = revision
        externalChangeRevision = revision
        committedPair = document to revision
        refreshHistoryFlags()
    }

    /** Marks load as in-progress. */
    fun markLoading() {
        mutateState {
            invalidateActiveTransactionLocked()
            viewedCopy = null
            load = DeckLoadState.Loading
            refreshHistoryFlags()
        }
    }

    /** Marks initial load failed with [errors]. */
    fun markLoadInvalid(errors: List<DocumentIssue>) {
        mutateState {
            invalidateActiveTransactionLocked()
            viewedCopy = null
            load = DeckLoadState.Invalid(errors)
            refreshHistoryFlags()
        }
    }

    /** Marks file as newer than supported format — read-only without entering strict decoder. */
    fun markReadOnlyNewerFormat(foundVersion: Int, supportedVersion: Int, message: String) {
        mutateState {
            invalidateActiveTransactionLocked()
            viewedCopy = null
            load = DeckLoadState.ReadOnlyNewerFormat(foundVersion, supportedVersion, message)
            sync = SyncState.ReadOnly(message)
            refreshHistoryFlags()
        }
    }

    /**
     * Applies an external file update as a new history entry while preserving undo history.
     * Any open gesture transaction is invalidated first so a stale `cancel()` cannot revert it.
     */
    fun applyExternalChange(
        newDocument: DeckDocument,
        label: String = "External change",
        markAsSaved: Boolean = true,
        issues: List<DocumentIssue>? = null,
    ) {
        val resolvedIssues = issues ?: validateDocument(newDocument)
        mutateState {
            invalidateActiveTransactionLocked()
            commitExternalDocumentLocked(newDocument, label, markAsSaved, resolvedIssues)
        }
    }

    /** Atomically applies [newDocument] when clean (and optionally at [expectedRevision]), or surfaces [conflictOnDirty]. */
    fun applyExternalChangeIfClean(
        newDocument: DeckDocument,
        conflictOnDirty: ConflictInfo? = null,
        label: String = "External change",
        issues: List<DocumentIssue>? = null,
        expectedRevision: Long? = null,
        markAsSaved: Boolean = true,
    ): DeckDocument? {
        val resolvedIssues = issues ?: validateDocument(newDocument)
        return mutateState {
            val expectedMismatch = expectedRevision != null && (revision != expectedRevision || sync is SyncState.ReadOnly)
            if (sync is SyncState.Conflict || expectedMismatch || revision > savedRevision || activeTransaction != null) {
                if (conflictOnDirty != null && sync !is SyncState.ReadOnly) sync = SyncState.Conflict(conflictOnDirty)
                return@mutateState null
            }
            val previousDoc = committedDocumentState
            commitExternalDocumentLocked(newDocument, label, markAsSaved, resolvedIssues)
            previousDoc
        }
    }

    private fun commitExternalDocumentLocked(
        newDocument: DeckDocument,
        label: String,
        markAsSaved: Boolean,
        resolvedIssues: List<DocumentIssue>,
    ) {
        if (viewedCopy != null) {
            // The file has a new version. It replaces the version from before the copy, not the copy.
            endCopyViewLocked()
            load = DeckLoadState.Loaded
        }
        if (committedDocumentState != newDocument) {
            val before = committedDocumentState
            pushCapped(undoStack, HistoryEntry(label, before))
            redoStack.clear()
            committedDocumentState = newDocument
            lastRejectedEditErrors = emptyList()
            lastRejectedEditLabel = null
            revision++
            committedPair = committedDocumentState to revision
            externalChangeRevision = revision
            onExternalChange?.invoke(before, newDocument)
            onDocumentCommitted?.invoke(before, newDocument, true)
        }
        lintIssues = resolvedIssues
        if (markAsSaved) {
            savedRevision = revision
            if (sync !is SyncState.ReadOnly) sync = SyncState.Saved
        } else {
            updateDirtySyncAfterCommit()
        }
        refreshHistoryFlags()
    }

    /**
     * Atomically updates [sync] to `Dirty` or `Saved` under [stateLock] based on current revision
     * and open-transaction state, optionally clearing error or conflict states.
     */
    fun reconcileSyncState(
        clearWriteFailed: Boolean = false,
        clearExternalInvalid: Boolean = false,
        clearConflict: Boolean = false,
    ) {
        mutateState {
            val canUpdate = when (sync) {
                is SyncState.Saved, is SyncState.Dirty -> true
                is SyncState.WriteFailed -> clearWriteFailed
                is SyncState.ExternalInvalid -> clearExternalInvalid
                is SyncState.Conflict -> clearConflict
                is SyncState.ReadOnly -> false
            }
            if (canUpdate) {
                sync = if (revision > savedRevision || activeTransaction != null) SyncState.Dirty else SyncState.Saved
            }
        }
    }

    /** Records that the writer persisted [persistedRevision] to disk. */
    fun markSaved(persistedRevision: Long) {
        mutateState {
            if (persistedRevision > savedRevision) {
                savedRevision = persistedRevision
            }
            if (sync !is SyncState.ReadOnly && sync !is SyncState.Conflict) {
                sync = if (revision > savedRevision) SyncState.Dirty else SyncState.Saved
            }
        }
    }

    /** Updates [sync] from the persistence layer (`DeckFileSync`). */
    fun setSyncState(newSync: SyncState) {
        mutateState {
            // A deck that can be saved again must hold its own version, or the copy goes into the file.
            if (newSync !is SyncState.ReadOnly) endCopyViewLocked()
            sync = newSync
            refreshHistoryFlags()
        }
    }

    /** Returns a copy of the undo stack labels oldest -> newest (useful for diagnostics & tests). */
    fun undoHistoryLabels(): List<String> = withDocumentLock(stateLock) {
        undoStack.map { it.label }
    }

    private fun <T> mutateState(block: () -> T): T {
        val result = withDocumentLock(stateLock) {
            Snapshot.withMutableSnapshot {
                block()
            }
        }
        Snapshot.sendApplyNotifications()
        return result
    }

    private fun invalidateActiveTransactionLocked() {
        activeTransaction?.markInactive()
        activeTransaction = null
        previewDocumentState = null
    }

    private fun updateDirtySyncAfterCommit() {
        when (sync) {
            is SyncState.ReadOnly,
            is SyncState.Conflict,
            is SyncState.ExternalInvalid,
            is SyncState.WriteFailed,
            -> Unit // Stay in conflict/external-invalid/write-failed/read-only until explicitly resolved; revision > savedRevision tracks dirty.
            is SyncState.Saved,
            is SyncState.Dirty,
            -> sync = if (revision > savedRevision) SyncState.Dirty else SyncState.Saved
        }
    }

    private fun pushCapped(stack: ArrayDeque<HistoryEntry>, entry: HistoryEntry) {
        if (maxHistorySize <= 0) return
        while (stack.size >= maxHistorySize) {
            stack.removeFirst()
        }
        stack.addLast(entry)
    }

    private fun refreshHistoryFlags() {
        // In a read-only deck, undo and redo do nothing.
        canUndo = (undoStack.isNotEmpty() && !isReadOnly) || activeTransaction != null
        canRedo = redoStack.isNotEmpty() && !isReadOnly && activeTransaction == null
        undoLabel = if (canUndo) activeTransaction?.label ?: undoStack.lastOrNull()?.label else null
        redoLabel = if (canRedo) redoStack.last().label else null
    }

    private inner class ActiveEditTransaction(
        override val label: String,
        private val snapshotAtBegin: DeckDocument,
        private val mergeKey: Any? = null,
        private val target: HistoryTarget? = null,
    ) : EditTransaction {
        override var isActive: Boolean = true
            private set

        fun markInactive() {
            isActive = false
        }

        override fun update(transform: (DeckDocument) -> DeckDocument) {
            val active = withDocumentLock(stateLock) { isActive }
            if (!active) return
            val nextPreview = transform(snapshotAtBegin)
            mutateState {
                if (!isActive) return@mutateState
                previewDocumentState = nextPreview
            }
        }

        override fun commit(): Boolean {
            val candidate = withDocumentLock(stateLock) {
                if (!isActive) return@withDocumentLock null
                previewDocumentState ?: snapshotAtBegin
            } ?: return false

            if (candidate == snapshotAtBegin) {
                return mutateState {
                    if (!isActive) return@mutateState false
                    isActive = false
                    activeTransaction = null
                    previewDocumentState = null
                    lastRejectedEditErrors = emptyList()
                    lastRejectedEditLabel = null
                    refreshHistoryFlags()
                    true
                }
            }

            val issues = validateDocument(candidate)
            val loadErrors = issues.filter { it.severity == IssueSeverity.LoadError }
            var rejected = false
            val committed = mutateState {
                if (!isActive) return@mutateState false
                isActive = false
                activeTransaction = null
                previewDocumentState = null
                if (loadErrors.isNotEmpty()) {
                    lastRejectedEditErrors = loadErrors
                    lastRejectedEditLabel = label
                    rejectedEditCount++
                    rejected = true
                    refreshHistoryFlags()
                    return@mutateState false
                }
                lastRejectedEditErrors = emptyList()
                lastRejectedEditLabel = null
                val top = undoStack.lastOrNull()
                if (mergeKey != null && top != null && top.mergeKey == mergeKey && top.revisionAfter == revision) {
                    // The same burst: the entry keeps the document from before its first edit. A burst
                    // that is back where it started leaves nothing to undo.
                    if (candidate == top.document) {
                        undoStack.removeLast()
                    } else {
                        undoStack[undoStack.lastIndex] = top.copy(revisionAfter = revision + 1)
                    }
                } else {
                    pushCapped(undoStack, HistoryEntry(label, snapshotAtBegin, mergeKey, revision + 1, target))
                }
                redoStack.clear()
                committedDocumentState = candidate
                lintIssues = issues
                revision++
                committedPair = committedDocumentState to revision
                updateDirtySyncAfterCommit()
                refreshHistoryFlags()
                onDocumentCommitted?.invoke(snapshotAtBegin, candidate, false)
                true
            }
            if (rejected) logRejectedEdit(loadErrors)
            return committed
        }

        override fun cancel() {
            mutateState {
                if (!isActive) return@mutateState
                isActive = false
                activeTransaction = null
                previewDocumentState = null
                refreshHistoryFlags()
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_HISTORY: Int = 200
    }
}
