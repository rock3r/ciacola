package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.sebastiano.ciacola.document.CLOSE_RECOVERY_LABEL
import dev.sebastiano.ciacola.document.CloseFlushResult
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.awaitSendsOfClosedStores
import dev.sebastiano.ciacola.review.markUnfinishedSends
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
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
) {
    /** Commits drafts and cancels open gestures. Plain code: it must not need a working composition. */
    @Volatile
    var prepareToLeave: (() -> Unit)? = null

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
     * @return `null` when everything is on disk, otherwise the reason the deck was not saved.
     */
    suspend fun saveAll(): String? {
        prepareToLeave?.let { prepare ->
            runCatching(prepare).onFailure { log.warn("Could not prepare to leave the deck: {}", it::class.simpleName) }
        }
        sessionNavigation?.flush()
        val reason = sessions.active.fileSync?.let { sync ->
            try {
                describeHeldClose(sync.flushOnClose())
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                "Saving the deck failed with ${t::class.simpleName}."
            }
        }
        reviewStore?.let { store ->
            // Wait for queued writes without closing the store: the app may stay open after a failure.
            val drained = withTimeoutOrNull(reviewFlushTimeoutMs) {
                store.awaitIdle()
                awaitSendsOfClosedStores()
            } != null
            if (!drained) log.warn("Review comments were still being written after {} ms", reviewFlushTimeoutMs)
            // Without a reason to stay open, the app exits now and nobody records how a send ends.
            if (!drained && reason == null) store.markUnfinishedSends()
        }
        return reason
    }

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

    /** Writes a recovery copy of the unsaved deck, then finishes the held exit. Stays open if that fails. */
    fun saveCopyThenExit(scope: CoroutineScope) {
        val exit = heldExit ?: return
        val sync = sessions.active.fileSync ?: return exitWithoutSaving()
        if (isSaving) return
        isSaving = true
        scope.launch {
            val saved = try {
                sync.saveRecoveryCopy(label = CLOSE_RECOVERY_LABEL)
            } finally {
                isSaving = false
            }
            saved.onSuccess {
                heldExit = null
                saveFailure = null
                exit()
            }.onFailure {
                log.warn("Could not save a recovery copy: {}", it::class.simpleName)
                saveFailure = "Saving a recovery copy also failed with ${it::class.simpleName}."
            }
        }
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
internal fun describeHeldClose(result: CloseFlushResult): String? = when (result) {
    CloseFlushResult.Clean -> null
    is CloseFlushResult.HeldConflict ->
        "The deck file changed on disk while Studio had unsaved edits, so Studio did not overwrite it."
    is CloseFlushResult.HeldWriteFailed -> "Writing the deck file failed: ${result.failure.message}"
    is CloseFlushResult.HeldExternalInvalid ->
        "The deck file on disk is not valid (${result.errors.size} problems), so Studio did not overwrite it."
}
