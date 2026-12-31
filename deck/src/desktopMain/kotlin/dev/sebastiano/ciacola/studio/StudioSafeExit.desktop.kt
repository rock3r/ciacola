package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.sebastiano.ciacola.document.CloseFlushResult
import dev.sebastiano.ciacola.inspector.sync.fileActionFailureReason
import dev.sebastiano.ciacola.inspector.sync.heldCloseText
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.inspector.sync.COPY_NOTES_FAILED
import dev.sebastiano.ciacola.inspector.sync.REFUSED_NOTES_REASON
import dev.sebastiano.ciacola.ui.DesktopClipboard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("dev.sebastiano.ciacola.SafeExit")

/**
 * Saves what Studio holds and only then exits. It works without the Studio window composition, so
 * the hot-reload problem window can use it while that composition is stuck on an error.
 *
 * Everything it saves lives outside composition: the active deck session comes from [sessions], and
 * the Studio composition registers its review store and its leave preparation while it runs.
 *
 * When the deck cannot be saved, [saveThenExit] does not exit. It records the reason in
 * [saveFailure], and the user can fix the cause or choose [exitWithoutSaving].
 */
@Stable
internal class StudioSafeExit(
    private val sessions: StudioDeckSessionHolder,
    private val reviewFlushTimeoutMs: Long = 1_500L,
    private val sessionNavigation: DeckSessionNavigationController? = null,
    private val copyText: (String) -> Boolean = DesktopClipboard::copyText,
) {
    /** Commits drafts and cancels open gestures. Plain code: it must not need a working composition. */
    @Volatile
    var prepareToLeave: (() -> Unit)? = null

    /** The typed notes that the deck refuses to save, or `null`. Plain code, as [prepareToLeave]. */
    @Volatile
    private var refusedNotes: (() -> String?)? = null

    /** Whether the exit is held only for the typed notes: the deck itself is saved. */
    var isHeldForNotes: Boolean by mutableStateOf(false)
        private set

    /** Uses [guard] for what the author typed: to save it, and to find what the deck refuses. */
    fun bindTypedText(guard: RefusedNotesGuard) {
        prepareToLeave = guard::saveTypedText
        refusedNotes = guard::refusedNotes
    }

    /** The review store of the active deck, while the Studio composition holds one. */
    @Volatile
    var reviewStore: ReviewCommentStore? = null

    /** Why the last save before exit failed, in plain words, or `null`. Never contains deck content. */
    var saveFailure: String? by mutableStateOf(null)
        private set

    var isSaving: Boolean by mutableStateOf(false)
        private set

    /**
     * Writes pending deck edits and waits for queued review-comment writes.
     *
     * @return `null` when everything is on disk, otherwise the reason why the deck or typed notes were not saved.
     */
    suspend fun saveAll(): String? {
        saveTypedText()
        sessionNavigation?.flush()
        var reason = saveDeck()
        val reviews = reviewStore?.let { ReviewsAtLeave(it, reviewFlushTimeoutMs) } ?: return reason
        reviews.write()
        // The user can edit the deck during each wait. Nothing suspends after the last look for edits.
        while (reason == null && hasNewEdits()) {
            reason = saveDeck()
            reviews.write()
        }
        if (reason != null) return reason
        reviews.giveUp()
        return if (hasNewEdits()) saveDeck() else null
    }

    /** The revision of the deck that the last [saveDeck] saved. */
    private var savedRevision = -1L

    private fun saveTypedText() {
        prepareToLeave?.let { prepare ->
            runCatching(prepare).onFailure { log.warn("Could not prepare to leave the deck: {}", it::class.simpleName) }
        }
    }

    private fun hasNewEdits(): Boolean {
        saveTypedText()
        return sessions.active.store.revision != savedRevision || refusedNotes?.invoke() != null
    }

    /** Saves the deck, again when the user edited it during the save. Returns the reason when it is not saved. */
    private suspend fun saveDeck(): String? {
        var deckReason: String?
        do {
            val session = sessions.active
            val store = session.store
            savedRevision = store.revision
            heldSave = null
            deckReason = try {
                val result = session.saveForClose()
                heldSave = heldSaveInFile(session, result, hasRefusedText = refusedNotes?.invoke() != null)
                describeHeldClose(result)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                "Saving the deck failed with ${t::class.simpleName}."
            }
        } while (deckReason == null && store.revision != savedRevision)
        isHeldForNotes = deckReason == null && refusedNotes?.invoke() != null
        return if (isHeldForNotes) REFUSED_NOTES_REASON else deckReason
    }

    /** Set while the last save of the deck wrote the file and still holds the exit back. */
    private var heldSave: HeldSaveInFile? by mutableStateOf(null)

    /** What [saveFailure] is about when the last save did write the deck file, or `null` when it did not. */
    val heldSaveTitle: String? get() = heldSave?.title

    /** Whether the deck file has every edit, so that an exit loses nothing. An edit after the save changes that. */
    val isEveryEditInFile: Boolean
        get() = heldSave?.let { it.savedRevision != null && it.savedRevision == it.store.revision } == true

    /** `true` when the exit that [saveFailure] holds back is a restart, `false` for a quit. */
    var heldExitIsRestart: Boolean by mutableStateOf(false)
        private set

    private var heldExit: (() -> Unit)? = null

    /**
     * Saves with [saveAll], then calls [onExit]. When the deck is not saved, the app stays open:
     * [saveFailure] says why, and [saveCopyThenExit] or [exitWithoutSaving] can finish the exit.
     */
    fun saveThenExit(scope: CoroutineScope, restart: Boolean, onExit: () -> Unit) {
        if (isSaving) return
        isSaving = true
        saveFailure = null
        scope.launch {
            val reason = try {
                saveAll()
            } finally {
                isSaving = false
            }
            if (reason == null) {
                heldExit = null
                onExit()
            } else {
                log.warn("The deck was not saved, so the app stays open")
                heldExit = onExit
                heldExitIsRestart = restart
                saveFailure = reason
            }
        }
    }

    /**
     * Writes a recovery copy of the unsaved deck, then finishes the held exit. Stays open if that fails, or
     * when typed notes are not in the copy. When [isHeldForNotes], it copies the notes to the clipboard instead.
     */
    fun saveCopyThenExit(scope: CoroutineScope) {
        val exit = heldExit ?: return
        if (isHeldForNotes) return copyNotesThenExit()
        val session = sessions.active
        if (session.fileSync == null) return exitWithoutSaving()
        if (isSaving) return
        isSaving = true
        scope.launch {
            val saved = try {
                session.saveRecoveryCopyForClose() ?: Result.failure(IllegalStateException("The deck has no file"))
            } finally {
                isSaving = false
            }
            saved.onSuccess {
                if (refusedNotes?.invoke() != null) {
                    isHeldForNotes = true
                    saveFailure = REFUSED_NOTES_REASON
                    return@launch
                }
                heldExit = null
                saveFailure = null
                exit()
            }.onFailure {
                log.warn("Could not save a recovery copy: {}", it::class.simpleName)
                saveFailure = "Studio could not save a recovery copy either. ${fileActionFailureReason(it)}"
            }
        }
    }

    private fun copyNotesThenExit() {
        val notes = refusedNotes?.invoke()
        if (notes != null && !copyText(notes)) saveFailure = COPY_NOTES_FAILED else exitWithoutSaving()
    }

    /** Finishes the held exit without saving the deck. Only for the explicit "without saving" action. */
    fun exitWithoutSaving() {
        val exit = heldExit ?: return
        log.warn("Exiting without saving the deck, as requested")
        heldExit = null
        saveFailure = null
        exit()
    }

    /** Cancels the held exit and keeps working in the app. */
    fun cancelHeldExit() {
        heldExit = null
        saveFailure = null
    }
}

/** Plain reason for a held close, or `null` when the deck is saved. It names no slide content. */
internal fun describeHeldClose(result: CloseFlushResult): String? = heldCloseText(result)
