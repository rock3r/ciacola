package dev.sebastiano.ciacola.document

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/** Reads [targetFile] for [DeckFileSync.open]. When it cannot be read, marks [store] invalid and returns `null`. */
internal fun readDeckFileOrMarkInvalid(targetFile: Path, store: DeckDocumentStore): ByteArray? {
    if (!Files.exists(targetFile)) {
        store.markLoadInvalid(
            listOf(
                DocumentIssue(
                    severity = IssueSeverity.LoadError,
                    code = "FILE_NOT_FOUND",
                    address = targetFile.toString(),
                    message = "Deck file does not exist: $targetFile",
                ),
            ),
        )
        return null
    }

    return try {
        Files.readAllBytes(targetFile)
    } catch (e: IOException) {
        store.markLoadInvalid(
            listOf(
                DocumentIssue(
                    severity = IssueSeverity.LoadError,
                    code = "IO_ERROR",
                    address = targetFile.toString(),
                    message = "Failed to read deck file: ${e.message}",
                ),
            ),
        )
        null
    }
}

/** What [DeckFileSync.flushOnClose] answers for the state that its last save left in [store]. */
internal fun closeFlushResultOf(store: DeckDocumentStore): CloseFlushResult = when (val st = store.sync) {
    is SyncState.Conflict -> CloseFlushResult.HeldConflict(st.info)
    is SyncState.WriteFailed -> CloseFlushResult.HeldWriteFailed(st.failure)
    is SyncState.ExternalInvalid -> CloseFlushResult.HeldExternalInvalid(st.errors)
    is SyncState.ReadOnly -> if (store.isDirty) {
        CloseFlushResult.HeldWriteFailed(
            WriteFailure.BeforeExchange("Cannot save unsaved edits while read-only: ${st.reason}"),
        )
    } else {
        CloseFlushResult.Clean
    }

    SyncState.Saved, SyncState.Dirty -> if (store.isDirty) {
        CloseFlushResult.HeldWriteFailed(
            WriteFailure.BeforeExchange("Unsaved edits remain in memory after close flush."),
        )
    } else {
        CloseFlushResult.Clean
    }
}

/** Why [document] must not be written to the deck file, or `null` when it can be. */
internal fun refusedSave(store: DeckDocumentStore, document: DeckDocument): WriteFailure? {
    val loadErrors = store.validateDocument(document).filter { it.severity == IssueSeverity.LoadError }
    if (loadErrors.isEmpty()) return null
    val detail = loadErrors.joinToString("; ") { "${it.address}: ${it.message}" }
    return WriteFailure.BeforeExchange("Refused to persist document with load errors: $detail")
}

/** The conflict for a version of [targetFile] on disk that Studio has not loaded and did not write over. */
internal fun unwrittenConflict(targetFile: Path, theirsHash: String, reason: String): ConflictInfo = ConflictInfo(
    kind = ConflictKind.Unwritten,
    targetPath = targetFile.toString(),
    theirsPath = targetFile.toString(),
    theirsHash = theirsHash,
    reason = reason,
)
