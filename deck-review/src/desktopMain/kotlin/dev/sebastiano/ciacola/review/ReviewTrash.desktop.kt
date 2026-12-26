package dev.sebastiano.ciacola.review

import androidx.compose.runtime.snapshots.SnapshotStateList

/**
 * The discarded comments of one deck, for Undo.
 *
 * It outlives its [ReviewCommentStore]: Studio opens a new store each time it switches deck, and a
 * discard must still be undoable when the author comes back.
 */
internal class ReviewTrash {
    val lock = Any()
    val comments = SnapshotStateList<SlideReviewComment>()

    /** Where each of [comments] was when it was discarded. Guarded by [lock]. */
    val discardedFrom = mutableMapOf<String, DiscardedFrom>()
}

/** Gives [store] the discarded comments that an earlier store of the same deck left. */
internal fun ReviewStageCoordinator.keepTrashOf(store: ReviewCommentStore) {
    store.trash = trashByDeck.getOrPut(store.storyboardDir) { store.trash }
}
