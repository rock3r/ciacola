package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.document.CiacolaDocumentCopy
import dev.sebastiano.ciacola.document.CiacolaDocumentSync
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.render.DocumentAssetReloader
import dev.sebastiano.ciacola.inspector.element.saveOpenTextEdits
import dev.sebastiano.ciacola.inspector.sync.DocumentSyncController
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Job

/**
 * Owns the deck session that Studio shows, and the resources of that session.
 *
 * The app launch creates this holder outside composition. A composition can leave and enter again
 * without a real deck change, for example when a code reload remounts the window. So the holder,
 * not a composition effect, decides when a [DeckFileSync] closes:
 * - [switchTo] closes the sync of the session it replaces;
 * - [close] closes the sync of the active session when the app exits.
 *
 * Both then also release the `.ciacola` document of that session, if it has one.
 *
 * The holder keeps no reference to a sync it closed: only the active session's sync stays reachable,
 * so an old document and its undo history can be collected. [DeckFileSync.close] is idempotent, so a
 * repeated close is safe. A composition only starts the background sync of the active session (see
 * [ActiveDeckFileSyncEffect]); it never closes it.
 *
 * @param closeSync Closes one sync. Tests replace it to count calls.
 */
@Stable
internal class StudioDeckSessionHolder(
    initial: ActiveDeckSession,
    private val closeSync: (DeckFileSync) -> Unit = DeckFileSync::close,
) {
    /** The session that Studio shows. */
    var active: ActiveDeckSession by mutableStateOf(initial)
        private set

    /** Number of real deck switches since launch. */
    var switchCount: Int by mutableIntStateOf(0)
        private set

    private val latestSwitchToken = AtomicInteger(initial.loadToken)
    private var isClosed = false

    /** Starts a new switch attempt and returns its token. A newer attempt makes older tokens stale. */
    fun nextSwitchToken(): Int = latestSwitchToken.incrementAndGet()

    /** `true` while [token] belongs to the latest switch attempt. */
    fun isLatestSwitchToken(token: Int): Boolean = latestSwitchToken.get() == token

    /**
     * Makes [next] the active session, then closes the sync of the session it replaces.
     * [alsoInSnapshot] runs in the same snapshot as the swap, for state that must change with it.
     */
    fun switchTo(next: ActiveDeckSession, alsoInSnapshot: () -> Unit = {}) {
        val previous = active
        Snapshot.withMutableSnapshot {
            switchCount++
            active = next
            alsoInSnapshot()
        }
        val keepsFiles = previous.fileSync != null && previous.fileSync === next.fileSync
        if (!keepsFiles) previous.closeFiles(closeSync)
    }

    /** Closes the sync of the active session. Call it once, when the app exits. */
    fun close() {
        if (isClosed) return
        isClosed = true
        active.closeFiles(closeSync)
    }
}

/**
 * Runs the background sync of [fileSync], and of the `.ciacola` document in [documentSync], while this composition is active.
 *
 * Leaving composition stops the watcher but keeps the sync open, so a remount starts it again.
 * [StudioDeckSessionHolder] closes the sync on a real deck switch or on app exit.
 */
@Composable
internal fun ActiveDeckFileSyncEffect(fileSync: DeckFileSync?, documentSync: CiacolaDocumentSync? = null) {
    LaunchedEffect(fileSync) {
        fileSync?.startBackgroundSync(this)
    }
    LaunchedEffect(documentSync) {
        documentSync?.startBackgroundSync(this)
    }
}

/**
 * Reloads the images of the deck in [store] when their files change on disk, while this composition
 * is active and [mayReload] is true. A deck inside the app has no files of its own to watch.
 */
@Composable
internal fun ActiveDeckAssetReloadEffect(
    store: DeckDocumentStore,
    source: DeckSource,
    assetsRootDir: String?,
    mayReload: () -> Boolean,
) {
    val latestMayReload by rememberUpdatedState(mayReload)
    LaunchedEffect(store, source, assetsRootDir) {
        if (source is DeckSource.File) DocumentAssetReloader({ store.document }, assetsRootDir) { latestMayReload() }.run()
    }
}

/**
 * Remembers the [DocumentSyncController] of the active deck, or `null` when the deck has no file sync.
 *
 * The controller runs the sync banner's actions in its own scope. Leaving composition, or a new
 * controller for a new deck, closes the old controller and cancels the actions it still runs. Each new
 * controller also looks for recovery copies with edits that the deck file does not have.
 */
@Composable
internal fun rememberDocumentSyncController(
    store: DeckDocumentStore,
    fileSync: DeckFileSync?,
    activeDeck: DeckEntry,
    documentCopy: CiacolaDocumentCopy? = null,
): DocumentSyncController? {
    val controller = remember(store, fileSync, activeDeck.id) {
        fileSync?.let { sync ->
            DocumentSyncController(
                store = store,
                fileSync = sync,
                onOpenRecoveryFile = { recoveryPath -> openRecoveryCopyIntoStore(recoveryPath, activeDeck, store) },
                documentCopy = documentCopy,
            )
        }
    }
    DisposableEffect(controller) { onDispose { controller?.close() } }
    LaunchedEffect(controller) { controller?.findCopiesWithUnsavedEdits() }
    return controller
}

/**
 * Opens the recovery picker from the menu bar once every text still being typed is in the document.
 * Neither the system menu bar nor the picker's own window takes the keyboard from a field, so without
 * this the text would still be open when a copy replaces the deck: Undo could not bring it back, and it
 * would be saved into the copy instead. Does nothing without [sync] or while it runs another action.
 */
internal fun openRecoveryPickerWithTypedText(workspace: StudioWorkspaceController, sync: DocumentSyncController?): Job? {
    if (sync == null || sync.isBusy) return null
    workspace.elementController.saveOpenTextEdits()
    workspace.pendingTextEdits.flushAll()
    return sync.startOpenRecoveryPicker()
}
