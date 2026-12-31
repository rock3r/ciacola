package dev.sebastiano.ciacola.document

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * Decides when [DeckFileSync] tries a failed save again by itself: soon after a new edit, because that can be the
 * fix, and else every [FAILED_WRITE_RETRY_MS]. [DeckFileSync] calls it with its IO lock held.
 */
internal class FailedSaveRetry(
    private val store: DeckDocumentStore,
    private val clock: SyncClock,
    private val debounceMs: Long,
) {
    private var attemptedMonoMs: Long? = null
    private var attemptedRevision = -1L
    private var seenRevision = -1L
    private var seenMonoMs = 0L

    /** A save starts now. An edit that comes later is a new one for [isDue]. */
    fun noteAttempt() {
        attemptedMonoMs = clock.monotonicTimeMillis()
        attemptedRevision = store.revision
    }

    /**
     * Whether the last save failed and it is time to try again. Call it at every poll: it also sees new edits.
     * It is always time when [isTargetMissing], because then nothing is written, and the author must know. It is
     * also time when an unfinished save waited for that file, and the file is back.
     */
    fun isDue(isTargetMissing: Boolean): Boolean {
        if (!store.hasRetryableFailure() || store.load != DeckLoadState.Loaded || store.hasOpenTransaction) return false
        val now = clock.monotonicTimeMillis()
        val revision = store.revision
        if (revision != seenRevision) {
            seenRevision = revision
            seenMonoMs = now
        }
        val attempted = attemptedMonoMs
        val waitedForFile = ((store.sync as? SyncState.WriteFailed)?.failure as? WriteFailure.AfterExchange)?.isFileMissing == true
        if (isTargetMissing || waitedForFile || attempted == null) return true
        val hasNewEdit = revision != attemptedRevision && now - seenMonoMs >= debounceMs
        return hasNewEdit || now - attempted >= FAILED_WRITE_RETRY_MS
    }
}

/**
 * Whether Studio may try the failed save again without asking. A missing file is different: only the author
 * decides to make a new one in the old place.
 */
internal fun DeckDocumentStore.hasRetryableFailure(): Boolean = when ((sync as? SyncState.WriteFailed)?.failure) {
    is WriteFailure.BeforeExchange, is WriteFailure.AfterExchange -> true
    is WriteFailure.FileMissing, null -> false
}

/** Reports [failure]. The state stays the same object when a retry failed in the same way as the save before it. */
internal fun DeckDocumentStore.setWriteFailed(failure: WriteFailure) {
    val current = (sync as? SyncState.WriteFailed)?.failure
    if (current == null || !current.isSameProblemAs(failure)) setSyncState(SyncState.WriteFailed(failure))
}

/** Reports a save that is in the deck file, but whose previous copy is still at [displacedAt]. */
internal fun DeckDocumentStore.setCleanUpFailed(displacedAt: Path, step: String, error: IOException) =
    setWriteFailed(WriteFailure.AfterExchange(displacedAt.toString(), "$step: ${error.message}", technicalCause = technicalCauseOf(error)))

private fun WriteFailure.isSameProblemAs(other: WriteFailure): Boolean = when (this) {
    is WriteFailure.BeforeExchange -> other is WriteFailure.BeforeExchange &&
        copy(message = message.withoutSaveIds()) == other.copy(message = other.message.withoutSaveIds())
    // The first attempt and the later ones fail in other steps, so only the message differs.
    is WriteFailure.AfterExchange -> other is WriteFailure.AfterExchange && copy(message = other.message) == other
    is WriteFailure.FileMissing -> this == other
}

/** Every save has a new id, and an error message can hold the path of a file that is named after it. */
private fun String.withoutSaveIds(): String = replace(SAVE_ID, "")

private val SAVE_ID = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

/** The save that [DeckFileSync] started and did not finish yet. */
internal data class InFlightSave(val txid: String, val revision: Long, val newHash: String) {
    /**
     * Whether the deck file already is this save, and the previous copy is out of [syncDir]. Without a journal,
     * the save then only lacked the last sync of its folder.
     */
    fun isInstalled(targetHash: String, syncDir: Path): Boolean =
        targetHash == newHash && Files.notExists(syncDir.resolve("$txid.tmp"))
}

/** Where the previous copy of the deck file is after the save [txid]. A failed clean-up can have moved it already. */
internal fun displacedFileOf(txid: String, syncDir: Path, quarantineDir: Path): Path {
    val tmpPath = syncDir.resolve("$txid.tmp")
    if (Files.exists(tmpPath)) return tmpPath
    // Windows can refuse the last step of a save, and then this version still has the name of that step.
    val halfWay = runCatching {
        Files.newDirectoryStream(syncDir, "$txid.tmp.*${WindowsAtomicFileOps.DISPLACED_SUFFIX}").use { it.firstOrNull() }
    }.getOrNull()
    if (halfWay != null) return halfWay
    val entries = runCatching { SyncFilesHelper.scanQuarantineEntries(quarantineDir, emptySet()) }.getOrDefault(emptyList())
    return entries.firstOrNull { it.txid == txid }?.path ?: tmpPath
}
