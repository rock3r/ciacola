package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.CloseFlushResult
import dev.sebastiano.ciacola.document.ConflictKind
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.WriteFailure
import dev.sebastiano.ciacola.inspector.sync.heldCloseTitle
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A save that wrote the deck file and still holds the exit back: Studio could not finish it, or the author has to
 * choose a version. [savedRevision] is the revision of [store] that the file has, or `null` when that is not certain.
 */
internal class HeldSaveInFile(val title: String, val store: DeckDocumentStore, val savedRevision: Long?)

/**
 * [result] as a [HeldSaveInFile], or `null` when the save did not write the deck file. With [hasRefusedText] the author
 * typed something that the deck does not take, so the file never has everything.
 */
internal suspend fun heldSaveInFile(
    session: ActiveDeckSession,
    result: CloseFlushResult,
    hasRefusedText: Boolean,
): HeldSaveInFile? {
    val wroteTheFile = when (result) {
        is CloseFlushResult.HeldWriteFailed -> result.failure is WriteFailure.AfterExchange
        is CloseFlushResult.HeldConflict -> result.conflict.kind == ConflictKind.Overwrote
        else -> false
    }
    if (!wroteTheFile) return null
    val savedRevision = if (hasRefusedText) null else revisionInFile(session)
    return HeldSaveInFile(heldCloseTitle(result), session.store, savedRevision)
}

/**
 * The revision that the deck file has, or `null` when the file is not the deck that Studio shows. It compares the file
 * itself, because the store still counts the edits of an unfinished save as unsaved. A `.ciacola` document is made from
 * the deck file later, so its edits never count as saved here.
 */
private suspend fun revisionInFile(session: ActiveDeckSession): Long? {
    val file = session.fileSync?.targetFile ?: return null
    if (session.documentCopy != null) return null
    val (document, revision) = session.store.committedSnapshot()
    val isInFile = withContext(Dispatchers.IO) {
        runCatching { Files.readString(file) == CanonicalJson.print(document) }.getOrDefault(false)
    }
    return revision.takeIf { isInFile }
}
