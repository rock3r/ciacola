package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.core.paths.deckAssetsFolderOfFile
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.document.CLOSE_RECOVERY_LABEL
import dev.sebastiano.ciacola.document.CiacolaDocumentOpening
import dev.sebastiano.ciacola.document.CiacolaDocumentSyncOptions
import dev.sebastiano.ciacola.document.CloseFlushResult
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.openCiacolaDocument
import dev.sebastiano.ciacola.document.reportTo
import java.nio.file.Path
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Opens the `.ciacola` [document]. Studio then edits the unpacked deck file as any other deck file, and the
 * session's [ActiveDeckSession.documentSync] writes the document back.
 *
 * A document that cannot be opened gives a session without a deck, which shows why. Reads and writes files, so it
 * must run off the UI thread.
 */
internal suspend fun openDocumentSession(
    entry: DeckEntry,
    document: Path,
    dataDir: Path,
    recoveryRootDir: Path,
    loadToken: Int,
    options: CiacolaDocumentSyncOptions = CiacolaDocumentSyncOptions(),
): ActiveDeckSession {
    val store = DeckDocumentStore(specimens = entry.specimens)
    // A drag, or text that is being typed, is not in the store as an edit until it ends. This order matters: when it
    // ends between the two reads, the second one sees the edit.
    val hasUnsavedEdits = { store.hasOpenTransaction || store.isDirty }
    val opening = openCiacolaDocument(document, dataDir, recoveryRootDir, hasUnsavedEdits, options)
    val copy = when (opening) {
        is CiacolaDocumentOpening.Editable -> opening.sync
        is CiacolaDocumentOpening.ReadOnly -> opening.view
        is CiacolaDocumentOpening.Unusable -> {
            opening.reportTo(store, document)
            val source = DeckSource.File(file = document, assetsDir = null, document = document)
            return ActiveDeckSession(entry, source, store, fileSync = null, loadToken = loadToken)
        }
    }
    var fileSync: DeckFileSync? = null
    try {
        val deckFile = copy.deckFile
        val opened = DeckFileSync(
            targetFile = deckFile,
            recoveryRootDir = recoveryRootDir,
            store = store,
            specimenRegistry = entry.specimens,
            readOnlyReason = (opening as? CiacolaDocumentOpening.ReadOnly)?.reason,
        )
        fileSync = opened
        opened.open()
        currentCoroutineContext().ensureActive()
        return ActiveDeckSession(
            entry = entry,
            source = DeckSource.File(
                file = deckFile,
                // Also when the document has no images yet: the deck id can change while the deck is open.
                assetsDir = deckAssetsFolderOfFile(deckFile),
                document = document,
                isView = opening is CiacolaDocumentOpening.ReadOnly,
            ),
            store = store,
            fileSync = opened,
            loadToken = loadToken,
            documentCopy = copy,
        )
    } catch (t: Throwable) {
        fileSync?.let { runCatching { it.close() } }
        runCatching { copy.close() }
        throw t
    }
}

/** Saves the deck file and then the document that is made from it. Only [CloseFlushResult.Clean] may close the deck. */
internal suspend fun ActiveDeckSession.saveForClose(): CloseFlushResult {
    val own = fileSync?.flushOnClose() ?: CloseFlushResult.Clean
    return if (own == CloseFlushResult.Clean) documentSync?.writeBackNow() ?: own else own
}

/**
 * Saves a recovery copy of a deck that [saveForClose] could not save, or returns `null` when it has no file. It is
 * the whole document when that has every edit, and the deck file alone when not.
 */
internal suspend fun ActiveDeckSession.saveRecoveryCopyForClose(): Result<Path>? {
    val sync = fileSync ?: return null
    val document = documentSync?.takeIf { store.sync == SyncState.Saved && !store.isDirty }
    return document?.saveRecoveryCopy(CLOSE_RECOVERY_LABEL)?.takeIf { it.isSuccess }
        ?: sync.saveRecoveryCopy(label = CLOSE_RECOVERY_LABEL)
}
