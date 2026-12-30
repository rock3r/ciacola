package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.decks.DECKS_DIR_SYSTEM_PROPERTY
import dev.sebastiano.ciacola.document.CloseFlushResult
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.inspector.sync.CloseGuardState
import dev.sebastiano.ciacola.inspector.sync.DocumentSyncController
import dev.sebastiano.ciacola.inspector.sync.ExportStoppingLeave
import dev.sebastiano.ciacola.isSameDeckTarget
import dev.sebastiano.ciacola.keepOpenDeck
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** One choice of the user: to open a deck, to open a recovery copy, or to leave the open deck. */
internal class DeckChoice

/**
 * The one rule for all ways to open or leave a deck: the choice that the user made last wins. Each way
 * calls [start] at the moment of the choice, before it reads any file. That stops the earlier choice at
 * whatever step it is: while it reads its file, saves the open deck, asks a question or loads the new deck.
 *
 * Close Deck cannot be stopped any more once the deck is saved and Studio writes the review comments. A choice from
 * then on waits in [openAfterClose] until the open deck is closed. Only a question about edits that the user made in
 * that time can still stop it ([holdClosing]).
 *
 * Only the UI thread uses it.
 *
 * @param onStopEarlier Stops the steps that come after the file was read.
 */
internal class LatestDeckChoice(private val onStopEarlier: () -> Unit = {}) {
    var latest: DeckChoice = DeckChoice()
        private set

    private var reading: Job? = null

    /** Starts a choice. [read] starts the work that finds out which deck it is, if that takes time. */
    fun start(read: () -> Job? = { null }): DeckChoice {
        val choice = DeckChoice()
        latest = choice
        reading?.cancel()
        // A deck that waits for Close Deck is an earlier choice too, also while this one still reads its file.
        closing?.let { it.end = it.close }
        heldClosing = null
        onStopEarlier()
        reading = read()
        return choice
    }

    /** Whether the user chose nothing after [choice]. */
    fun isLatest(choice: DeckChoice): Boolean = latest === choice

    /** A Close Deck or a Quit that cannot be stopped. [end] is what the user wants when the rest of the deck is saved. */
    private class Closing(val close: () -> Unit, var end: () -> Unit = close, var isClosed: Boolean = false)

    private var closing: Closing? = null

    /** The close that waits for the answer of the user. */
    private var heldClosing: Closing? = null

    /** Whether Close Deck or Quit cannot be stopped any more. It stays `true` when the deck is closed. */
    val isClosing: Boolean get() = closing != null

    /** Close Deck or Quit cannot be stopped from now on. [close] closes the deck, or the app, when [finishClosing] runs. */
    fun startClosing(close: () -> Unit) {
        closing = Closing(close)
    }

    /** Studio asks the user, who can stay. So nothing closes until [resumeClosing], and a new choice works as usual. */
    fun holdClosing() {
        heldClosing = closing
        closing = null
    }

    /** The user leaves after all: goes on with the close of [holdClosing], and with what the user chose during it. */
    fun resumeClosing() {
        closing = heldClosing ?: return
        heldClosing = null
    }

    /**
     * Keeps [open], which opens the deck that the user chose, until the open deck is closed. The newest one
     * replaces an earlier one. It does not start a choice. It runs [open] at once when the deck is closed already,
     * for example because a file dialog was open for that long. Returns `false`, and does nothing, when no deck closes.
     */
    fun openAfterClose(open: () -> Unit): Boolean {
        val current = closing ?: return false
        if (current.isClosed) open() else current.end = { current.close(); open() }
        return true
    }

    /** As [openAfterClose], for a new choice: it stops an earlier one that still reads its file. */
    fun chooseAfterClose(open: () -> Unit): Boolean {
        if (!isClosing) return false
        start()
        return openAfterClose(open)
    }

    /** As [chooseAfterClose], for Close Deck and Quit: [leave] takes the place of the deck that would open. */
    fun leaveInstead(leave: (close: () -> Unit) -> Unit): Boolean {
        val current = closing?.takeUnless { it.isClosed } ?: return false
        start()
        current.end = { leave(current.close) }
        return true
    }

    /** Everything of the open deck is saved: closes it, and then does what the user chose last. */
    fun finishClosing() {
        val current = closing?.takeUnless { it.isClosed } ?: return
        current.isClosed = true
        current.end()
    }
}

/**
 * Leaves the open deck of Studio, for another deck or for good: it saves the open deck, asks when it
 * cannot, loads the next deck and shows it. [choices] decides which deck that is.
 *
 * @param loads Runs [openSession]. It knows the loads that were stopped but did not end yet.
 * @param openSession Opens a deck off the UI thread, with the load token that it gets.
 * @param openWithoutStudio Opens a deck once Studio closed the open one, as the welcome window does.
 * @param exportGuard Asks first when Close Deck or Quit stops a running export. `null` never asks.
 * @param onSwap Runs just before the next deck shows, to end what belongs to the open one.
 */
@Stable
internal class StudioDeckSwitch(
    private val sessions: StudioDeckSessionHolder,
    private val workspace: StudioWorkspaceController,
    private val notesGuard: RefusedNotesGuard,
    private val scope: CoroutineScope,
    private val loads: DeckLoads,
    private val openSession: suspend (DeckEntry, Int) -> ActiveDeckSession,
    private val openWithoutStudio: (DeckEntry) -> Unit,
    private val exportGuard: RunningExportGuard? = null,
    private val onSwap: () -> Unit,
) {
    val choices = LatestDeckChoice(::stopEarlierChoice)
    val timer = DeckSwitchTimer()

    /** The deck that loads now. Studio still shows the open one. */
    private var loadingDeck: DeckEntry? by mutableStateOf(null)
    private var loading: Job? = null

    /** Whether the open deck is being saved to leave it. */
    private var isSaving by mutableStateOf(false)

    /** What the user wanted when the deck could not be saved. The close dialog finishes it or drops it. */
    private var heldLeave: (() -> Unit)? = null

    /**
     * Whether Studio is leaving the open deck, also while a dialog asks about unsaved changes. Typed text
     * was saved before that began, so no text field takes new text until Studio left the deck or stays.
     */
    val isLeavingDeck: () -> Boolean = {
        loadingDeck != null || isSaving || notesGuard.isAsking ||
            workspace.syncController?.let { it.closeGuard !is CloseGuardState.Idle } == true
    }

    /** The user chose [target], for example in the deck list. */
    fun chooseDeck(target: DeckEntry) {
        // It is loading already. A new start would make a slow disk read it again.
        if (loadingDeck?.let { isSameDeckTarget(it, target) } == true) return
        choices.start()
        openDeck(target)
    }

    /**
     * The user chose the deck at [index] of a list that [refresh] first reads again. While the open deck closes,
     * Studio can go away before that ends, so the deck comes from [shown], the list that the user sees.
     */
    fun chooseDeckAt(index: Int, shown: () -> List<DeckEntry>, refresh: (onResult: (List<DeckEntry>) -> Unit) -> Job) {
        if (choices.isClosing) return shown().getOrNull(index)?.let(::chooseDeck) ?: Unit
        choices.start { refresh { decks -> decks.getOrNull(index)?.let { openDeck(it) } } }
    }

    /** The user chose Quit. Saves the open deck, writes [rest], and calls [onLeft]. */
    fun chooseToLeave(rest: LeaveRest = LeaveRest.None, onLeft: () -> Unit) {
        // The deck that closes is saved already, and its rest is being written.
        if (choices.leaveInstead { onLeft() }) return
        askAboutExport(ExportStoppingLeave.Quit) { startLeaving(rest, onLeft) }
    }

    /**
     * The user chose Close Deck. Saves the open deck, writes [rest], and calls [close]. A deck that the user
     * chooses while Studio writes [rest] opens after that.
     */
    fun chooseToClose(rest: LeaveRest, close: () -> Unit) {
        if (choices.leaveInstead { closeNow -> closeNow() }) return
        askAboutExport(ExportStoppingLeave.CloseDeck) { startLeaving(rest, close) }
    }

    /** Asks before a choice starts, because a choice stops the earlier one. "Keep Exporting" must change nothing. */
    private fun askAboutExport(leave: ExportStoppingLeave, onLeave: () -> Unit) =
        exportGuard?.askBefore(leave, onLeave) ?: onLeave()

    private fun startLeaving(rest: LeaveRest, close: () -> Unit) {
        choices.start()
        leaveOpenDeck {
            choices.startClosing(close)
            finishLeaving(rest)
        }
    }

    /**
     * Writes [rest], and then closes the deck. The user can edit the deck in that time, so this saves it again when it
     * changed. Nothing suspends between the last look for edits and the close, so no edit can come in between.
     */
    private fun finishLeaving(rest: LeaveRest) {
        val left = LeftDeck()
        scope.launch {
            rest.write()
            if (savesNewEdits(rest, left)) return@launch
            rest.giveUp()
            if (!savesNewEdits(rest, left)) choices.finishClosing()
        }
    }

    /** The open deck as it was saved, or as the user chose to leave it. */
    private inner class LeftDeck {
        private val revision = workspace.syncController?.store?.revision
        private val wasInDocument = isInDocument()

        // Only what is in memory: the disk may not answer, and the deck is saved already.
        private fun isInDocument() = workspace.syncController?.documentSync?.let { it.sync == SyncState.Saved } ?: true

        fun hasNewEdits(): Boolean =
            workspace.syncController?.store?.revision != revision || (wasInDocument && !isInDocument())
    }

    /**
     * Saves what the user typed or edited after [left], and then goes on with [finishLeaving]. Returns `false` when
     * there is nothing. When Studio must ask, the user can stay, so the close is held until the answer.
     */
    private fun savesNewEdits(rest: LeaveRest, left: LeftDeck): Boolean {
        val asks = notesGuard.asksBeforeLeaving {
            choices.resumeClosing()
            if (!savesNewEdits(rest, left)) finishLeaving(rest)
        }
        if (asks) {
            choices.holdClosing()
            return true
        }
        if (!left.hasNewEdits()) return false
        saveOpenDeck(
            isWanted = { true },
            onHeld = {
                choices.holdClosing()
                heldLeave = {
                    choices.resumeClosing()
                    finishLeaving(rest)
                }
            },
            onSaved = { finishLeaving(rest) },
        )
        return true
    }

    /**
     * Opens [target] for the choice that is the latest one. It does not start a choice, so call it only
     * from work that a newer choice stops. [fromFilePicker] is explained at [keepsOpenDeck].
     */
    fun openDeck(target: DeckEntry, fromFilePicker: Boolean = false) {
        if (choices.openAfterClose { openWithoutStudio(target) }) return
        if (keepsOpenDeck(target, fromFilePicker)) return
        leaveOpenDeck { load(target, fromFilePicker) }
    }

    /**
     * Whether [target] is the open deck, which then stays. With [fromFilePicker], the user chose a file, so
     * a read-only deck is tried again.
     */
    fun keepsOpenDeck(target: DeckEntry, fromFilePicker: Boolean = false): Boolean = keepOpenDeck(
        target = target,
        sessions = sessions,
        isSwitching = loadingDeck != null,
        decksDirProperty = System.getProperty(DECKS_DIR_SYSTEM_PROPERTY),
        fromFilePicker = fromFilePicker,
        stopSwitch = ::stopLoading,
    )

    /** The close dialog made a recovery copy, so the leave that it held can go on. */
    fun finishHeldLeave() {
        val leave = heldLeave
        heldLeave = null
        leave?.invoke()
    }

    private fun stopLoading() {
        loading?.cancel()
        loadingDeck = null
    }

    private fun stopEarlierChoice() {
        // The token of the stopped load gets old, so it can no longer change anything here.
        sessions.nextSwitchToken()
        stopLoading()
        isSaving = false
        heldLeave = null
        // A question about the earlier choice has no meaning any more. The typed notes stay in their field.
        notesGuard.stay()
        exportGuard?.keepExporting()
        workspace.syncController?.cancelCloseGuard()
    }

    /** Ends gestures and saves typed text and the deck, then calls [onSaved]. It asks when it cannot save. */
    private fun leaveOpenDeck(onSaved: () -> Unit) {
        val choice = choices.latest
        notesGuard.leaveDeck {
            saveOpenDeck(isWanted = { choices.isLatest(choice) }, onHeld = { heldLeave = onSaved }, onSaved = onSaved)
        }
    }

    /**
     * Saves the open deck, and then calls [onSaved], or [onHeld] when the close dialog asks. A newer choice does not
     * interrupt the save. It only drops what comes after it, when [isWanted] returns `false`.
     */
    private fun saveOpenDeck(isWanted: () -> Boolean, onHeld: () -> Unit, onSaved: () -> Unit) {
        val sync = workspace.syncController ?: return onSaved()
        isSaving = true
        scope.launch {
            try {
                val isSaved = saveWithNewEdits(sync, isWanted) is CloseFlushResult.Clean
                if (isWanted()) {
                    if (isSaved) onSaved() else onHeld()
                } else if (!isSaved && heldLeave == null) {
                    // The question is about a choice that is gone.
                    sync.cancelCloseGuard()
                }
            } finally {
                if (isWanted()) isSaving = false
            }
        }
    }

    /** Saves the deck again when the user edited it during the save. Nothing suspends after the last look for edits. */
    private suspend fun saveWithNewEdits(sync: DocumentSyncController, isWanted: () -> Boolean): CloseFlushResult {
        while (true) {
            val revision = sync.store.revision
            val result = sync.requestClose(onAllowClose = {})
            if (sync.store.revision == revision || !isWanted()) return result
            if (result !is CloseFlushResult.Clean) {
                // Held only because of the new edit: the next save has it, so there is nothing to ask.
                val isOnlyBehind = sync.syncState == SyncState.Saved || sync.syncState == SyncState.Dirty
                if (!isOnlyBehind) return result
                sync.cancelCloseGuard()
            }
        }
    }

    private fun load(target: DeckEntry, fromFilePicker: Boolean) {
        if (keepsOpenDeck(target, fromFilePicker)) return
        loading?.cancel()
        val token = sessions.nextSwitchToken()
        val outgoing = sessions.active
        val sync = workspace.syncController
        val outgoingRevision = outgoing.store.revision
        val outgoingDirty = outgoing.store.isDirty
        // The deck was saved just before, so a document that is still behind is one that the user chose to leave.
        val documentLeftBehind = sync?.documentSync?.let { it.sync != SyncState.Saved } == true
        loadingDeck = target
        timer.markRequested(outgoing.entry.id, target.id)
        loading = scope.launch {
            // The opened deck until Studio shows it. Its file lock is released on every other way out.
            var unusedSession: ActiveDeckSession? = null
            try {
                val nextSession = loads.load(target, release = { it.closeFiles() }) { openSession(target, token) }
                unusedSession = nextSession
                timer.markPreOpened()
                if (!sessions.isLatestSwitchToken(token)) return@launch
                if (notesGuard.asksBeforeLeaving { load(target, fromFilePicker) }) return@launch
                if (!flushOutgoingBeforeSwap(sync, outgoingRevision, outgoingDirty, documentLeftBehind)) {
                    heldLeave = { load(target, fromFilePicker) }
                    return@launch
                }
                if (!sessions.isLatestSwitchToken(token)) return@launch
                onSwap()
                sessions.switchTo(nextSession) { loadingDeck = null }
                unusedSession = null
                awaitNextDrawnFrame()
                timer.markFirstFrameDrawn()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                // A load can fail just when the user stops it. The user does not want that deck any more.
                ensureActive()
                workspace.showDeckOpenFailed(target.title, t)
            } finally {
                unusedSession?.closeFiles()
                if (sessions.isLatestSwitchToken(token)) loadingDeck = null
            }
        }
    }
}

/** The [StudioDeckSwitch] of [workspace]. Opening a recovery copy counts as a choice too. */
@Composable
internal fun rememberStudioDeckSwitch(
    sessions: StudioDeckSessionHolder,
    workspace: StudioWorkspaceController,
    notesGuard: RefusedNotesGuard,
    scope: CoroutineScope,
    loads: DeckLoads,
    openSession: suspend (DeckEntry, Int) -> ActiveDeckSession,
    openWithoutStudio: (DeckEntry) -> Unit,
    exportGuard: RunningExportGuard? = null,
    onSwap: () -> Unit,
): StudioDeckSwitch {
    val latestOnSwap by rememberUpdatedState(onSwap)
    val deckSwitch = remember(sessions, workspace, notesGuard, scope, loads, exportGuard) {
        StudioDeckSwitch(sessions, workspace, notesGuard, scope, loads, openSession, openWithoutStudio, exportGuard) { latestOnSwap() }
    }
    SideEffect {
        workspace.pendingTextEdits.leavingProvider = deckSwitch.isLeavingDeck
        workspace.syncController?.onRecoveryCopyChosen = { deckSwitch.choices.start() }
    }
    return deckSwitch
}
