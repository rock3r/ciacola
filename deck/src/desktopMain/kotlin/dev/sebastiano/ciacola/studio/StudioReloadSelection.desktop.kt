package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import dev.sebastiano.ciacola.inspector.element.pruneSelectionAfterReload

/**
 * After a reload of the deck file, takes the elements that are gone out of the stage selection, as Undo
 * and Redo do. The timeline drops its own rows when it has planned the reloaded deck.
 */
@Composable
internal fun StudioReloadSelectionEffect(workspace: StudioWorkspaceController) {
    LaunchedEffect(workspace) {
        snapshotFlow { workspace.store.externalChangeRevision }.collect {
            workspace.elementController.pruneSelectionAfterReload()
        }
    }
}
