package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.isValidDeckId
import dev.sebastiano.ciacola.review.ReviewQueueFile
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.withContext

/**
 * The review folder of the deck in [session] ([reviewDirForDeckFile]). It stays the same while the deck is open, also when
 * the id in the deck file changes. The new id is then recorded in the folder, so that the review commands and the next
 * open find it too.
 */
@Composable
internal fun rememberDeckReviewFolder(storageRoot: Path, session: ActiveDeckSession, deckFilePath: String?): Path {
    val deckId = session.entry.id
    val folder = remember(storageRoot, deckId, deckFilePath) {
        reviewDirForDeckFile(storageRoot, deckId, deckFilePath?.let { Path.of(it) })
    }
    LaunchedEffect(storageRoot, folder, deckFilePath, session.store) {
        if (deckFilePath != null) recordIdChanges(storageRoot, folder, Path.of(deckFilePath), session.store)
    }
    return folder
}

private suspend fun recordIdChanges(storageRoot: Path, folder: Path, deckFile: Path, store: DeckDocumentStore) {
    // The first id is no change: Studio did not see what happened to the file before it opened.
    var known: String? = null
    snapshotFlow {
        // A read-only deck can show a recovery copy, which can have the id of another deck.
        store.committedDocument.id.takeIf { store.load == DeckLoadState.Loaded && !store.isReadOnly && isValidDeckId(it) }
    }.filterNotNull().collect { id ->
        val from = known ?: id
        while (true) {
            try {
                if (withContext(Dispatchers.IO) { recordDeckId(storageRoot, folder, deckFile, from, to = id) }) known = id
                break
            } catch (_: ReviewQueueFile.Busy) {
                delay(RETRY_MILLIS)
            }
        }
    }
}

private const val RETRY_MILLIS = 1_000L
