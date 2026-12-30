package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import java.nio.file.Path
import kotlinx.coroutines.CancellationException

/**
 * App-log lines for [DeckFileSync] saves and external reloads: one line per save attempt and one
 * per external version of the file. Attempts that fail in the same way one after the other share one
 * line. Logging never changes what the sync engine does.
 *
 * Only ids, counts, revisions, durations, paths and the technical cause of a failure are logged;
 * issue messages are left out because they can quote slide content.
 */
internal class DeckSyncLog(private val targetFile: Path, private val store: DeckDocumentStore) {
    /** Hash of the last external version logged; the watcher re-reads an invalid file on every poll. */
    private var lastLoggedExternalHash: String? = null

    /** How the last attempt ended when it did not save. `null` after one that did. */
    private var lastUnsavedOutcome: SyncState? = null

    /** Runs a save attempt and logs its outcome, or the exception it throws. */
    suspend fun save(write: suspend () -> Unit) {
        val startNanos = System.nanoTime()
        val revisionBefore = store.savedRevision
        try {
            write()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            CiacolaLoggers.Deck.warn("Saving {} failed after {} ms", targetFile, CiacolaLoggers.elapsedMs(startNanos), t)
            throw t
        }
        logSaveOutcome(revisionBefore, CiacolaLoggers.elapsedMs(startNanos))
    }

    /**
     * Runs [finish], the end of an interrupted save, which returns whether it worked. Logs it when it failed,
     * or saved a revision.
     */
    suspend fun finishInterrupted(finish: suspend () -> Boolean): Boolean {
        val startNanos = System.nanoTime()
        val revisionBefore = store.savedRevision
        val isFinished = finish()
        // An outside version that was loaded meanwhile has its own line.
        val hasSaved = store.savedRevision != revisionBefore && store.savedRevision != store.externalChangeRevision
        if (!isFinished || hasSaved) logSaveOutcome(revisionBefore, CiacolaLoggers.elapsedMs(startNanos))
        return isFinished
    }

    /** Applies the external version with [currentHash] and logs the outcome, once per version. */
    suspend fun reload(currentHash: String, apply: suspend () -> DeckDecodeResult) {
        val startNanos = System.nanoTime()
        val wasInvalid = store.load is DeckLoadState.Invalid
        val revisionBefore = store.revision
        val outcome = apply()
        if (currentHash == lastLoggedExternalHash) return
        lastLoggedExternalHash = currentHash
        logReloadOutcome(outcome, wasInvalid, revisionBefore, CiacolaLoggers.elapsedMs(startNanos))
    }

    private fun logSaveOutcome(revisionBefore: Long, durationMs: Long) {
        val document = store.committedDocument
        val state = store.sync
        if (store.savedRevision != revisionBefore && state !is SyncState.Conflict) {
            lastUnsavedOutcome = null
            CiacolaLoggers.Deck.info(
                "Saved deck {} ({} slides, revision {}) to {} in {} ms",
                document.id,
                document.slides.size,
                store.savedRevision,
                targetFile,
                durationMs,
            )
        } else {
            logUnsaved(state, durationMs)
        }
    }

    /** Logs the failure that ended a save before it started, when it is another one than the last. */
    fun failedBeforeSave() = logUnsaved(store.sync, durationMs = 0L)

    private fun logUnsaved(state: SyncState, durationMs: Long) {
        if (state == lastUnsavedOutcome) return
        lastUnsavedOutcome = state
        CiacolaLoggers.Deck.warn(
            "Deck {} save to {} ended as {} after {} ms",
            store.committedDocument.id,
            targetFile,
            describeSyncState(state),
            durationMs,
        )
    }

    private fun logReloadOutcome(outcome: DeckDecodeResult, wasInvalid: Boolean, revisionBefore: Long, durationMs: Long) {
        val log = CiacolaLoggers.Deck
        val document = store.committedDocument
        when (outcome) {
            is DeckDecodeResult.Success -> when {
                wasInvalid && store.load == DeckLoadState.Loaded -> log.info(
                    "Reloaded deck {} ({} slides) from {} after it was invalid, in {} ms",
                    document.id,
                    document.slides.size,
                    targetFile,
                    durationMs,
                )

                store.revision != revisionBefore -> log.info(
                    "Reloaded deck {} ({} slides) after an external change to {}, in {} ms",
                    document.id,
                    document.slides.size,
                    targetFile,
                    durationMs,
                )

                store.sync is SyncState.Conflict -> log.warn(
                    "External change to {} conflicts with unsaved edits in deck {}; kept Studio's version",
                    targetFile,
                    document.id,
                )

                else -> Unit
            }

            is DeckDecodeResult.Failure -> log.warn(
                "External change to {} is invalid ({} errors); kept the last good version",
                targetFile,
                outcome.errors.size,
            )

            is DeckDecodeResult.ReadOnlyNewerFormat -> log.warn(
                "External change to {} uses format {} (newer than {}); the deck is now read-only",
                targetFile,
                outcome.foundVersion,
                outcome.supportedVersion,
            )
        }
    }

    companion object {
        /**
         * A log-safe summary of [state]: its kind, and for a write failure the text before the
         * first colon, which names the failed step but not details that may quote the deck, and
         * the technical cause, which never quotes it.
         */
        fun describeSyncState(state: SyncState): String = when (state) {
            SyncState.Saved -> "Saved"
            SyncState.Dirty -> "Dirty (not written)"
            is SyncState.Conflict -> "Conflict (${state.info.kind})"
            is SyncState.ExternalInvalid -> "ExternalInvalid (${state.errors.size} errors)"
            is SyncState.ReadOnly -> "ReadOnly"
            is SyncState.WriteFailed -> {
                val step = "${state.failure::class.simpleName}: ${state.failure.message.substringBefore(':')}"
                val cause = when (val failure = state.failure) {
                    is WriteFailure.BeforeExchange -> failure.technicalCause
                    is WriteFailure.AfterExchange -> failure.technicalCause
                    is WriteFailure.FileMissing -> null
                }
                if (cause == null) "WriteFailed ($step)" else "WriteFailed ($step; $cause)"
            }
        }
    }
}
