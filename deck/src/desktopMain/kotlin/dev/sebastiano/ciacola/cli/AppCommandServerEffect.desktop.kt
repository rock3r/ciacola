package dev.sebastiano.ciacola.cli

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.SyncState

/**
 * Runs an [AppCommandServer] while the Studio window is open and keeps it told which deck file is
 * open, whether the app presents and whether the deck has unsaved changes. The unsaved state is
 * read in a snapshot flow, so a save does not recompose the caller. [source] is where the open deck comes from.
 */
@Composable
internal fun AppCommandServerEffect(deckFilePath: String?, source: DeckSource, presenting: Boolean, store: DeckDocumentStore) {
    val server = remember { AppCommandServer.startOrNull() }
    DisposableEffect(server) { onDispose { server?.close() } }
    if (server == null) return
    val deckPath = remember(deckFilePath) { deckFilePath?.let(::canonicalDeckPath) }
    val openFile = remember(source) { (source as? DeckSource.File)?.let { canonicalDeckPath(it.place.toString()) } }
    LaunchedEffect(server, store, deckPath, openFile, presenting) {
        snapshotFlow { hasUnsavedChanges(store) }.collect { unsaved ->
            server.state = AppCommandAppState(deckPath, presenting, unsaved, openFile)
        }
    }
}

/**
 * Whether [store] holds changes that its file does not have. A read-only deck, such as one that
 * another Studio has locked, usually has none: there is nothing to save or undo in it.
 */
internal fun hasUnsavedChanges(store: DeckDocumentStore): Boolean = when (store.sync) {
    SyncState.Saved, is SyncState.ReadOnly -> store.isDirty
    else -> true
}
