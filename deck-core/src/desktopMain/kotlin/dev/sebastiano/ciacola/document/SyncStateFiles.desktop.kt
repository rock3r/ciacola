package dev.sebastiano.ciacola.document

import java.nio.file.Path

/**
 * Whether this state still names [file]: the other version that an open conflict offers to load, or the
 * previous copy of a save that did not finish. The sweep never deletes or renames such a file, and the
 * author cannot dismiss it.
 */
fun SyncState.stillNeeds(file: Path): Boolean = when (this) {
    is SyncState.Conflict -> Path.of(info.theirsPath) == file
    is SyncState.WriteFailed -> (failure as? WriteFailure.AfterExchange)?.let { Path.of(it.displacedAt) } == file
    SyncState.Saved, SyncState.Dirty, is SyncState.ExternalInvalid, is SyncState.ReadOnly -> false
}
