package dev.sebastiano.ciacola.review

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/**
 * The changes of the open deck since the comment composer opened.
 *
 * The composer keeps the Build Step, the animation and the elements that it opened on. The deck can change
 * while the author types, for example in the timeline when it has its own window. A saved comment
 * follows such a change ([CommentStepFollower]), and [follow] does the same for the comment that is not saved yet.
 */
internal class ComposerSlideEdits {
    private var edits by mutableStateOf(emptyList<SlideEdit>())

    @Synchronized
    fun add(changes: List<SlideEdit>) {
        if (changes.isNotEmpty()) edits = edits + changes
    }

    /** [draft], which has the places from when the composer opened, with the places that it has now. */
    fun follow(draft: SlideReviewComment): SlideReviewComment {
        val follower = CommentStepFollower()
        return edits.fold(listOf(draft)) { comments, edit -> follower.follow(edit, comments) }.single()
    }
}

/** Collects the changes of the deck of [store] for as long as the composer for [pending] is open. */
@Composable
internal fun rememberComposerSlideEdits(store: ReviewCommentStore, pending: PendingReviewSelection): ComposerSlideEdits {
    val edits = remember(store, pending) { ComposerSlideEdits() }
    DisposableEffect(store, edits) {
        store.composerSlideEdits = edits
        onDispose { if (store.composerSlideEdits === edits) store.composerSlideEdits = null }
    }
    return edits
}
