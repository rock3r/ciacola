package dev.sebastiano.ciacola.review

import androidx.compose.runtime.snapshots.Snapshot
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SlideStepMoves
import java.io.IOException

/** One slide before and after a committed change. [external] is true when Studio did not make the change. */
internal class SlideEdit(val before: SlideSpec, val after: SlideSpec, val external: Boolean) {
    val changesStepCount: Boolean get() = before.beats.size != after.beats.size
}

/** The slides that are in both documents and that the change touched. */
internal fun slideEditsOf(before: DeckDocument, after: DeckDocument, external: Boolean): List<SlideEdit> {
    val old = before.slides.associateBy { it.id }
    return after.slides.mapNotNull { slide ->
        old[slide.id]?.takeIf { it !== slide }?.let { SlideEdit(it, slide, external) }
    }
}

/** The parts of a comment that depend on its step or on its animation's place. */
private class CommentPlace(val step: Int, val animation: ReviewAnimationRef?, val targetLabel: String)

/**
 * Moves comments with their Build Step and their animation.
 *
 * It keeps where the comments were on each slide that an edit replaced. Undo and redo bring back that
 * same slide object, and then each comment goes back to exactly where it was, also when its step had
 * been merged into another one. A comment written since then moves by [SlideStepMoves].
 */
internal class CommentStepFollower {
    private class Remembered(val slide: SlideSpec, val places: Map<String, CommentPlace>)

    private val remembered = ArrayDeque<Remembered>()

    /** [comments] as they are after [edit]. Doing the same edit again gives the same result. */
    fun follow(edit: SlideEdit, comments: List<SlideReviewComment>): List<SlideReviewComment> {
        val slideId = edit.after.id
        val here = comments.filter { it.slideId == slideId }
        if (here.isEmpty()) return comments
        val back = placesOn(edit.after, edit.external)
        val steps = if (edit.external) null else SlideStepMoves.steps(edit.before, edit.after)
        remembered.removeAll { it.slide === edit.before }
        remembered.addLast(Remembered(edit.before, here.associate { it.id to it.place() }))
        while (remembered.size > MAX_REMEMBERED) remembered.removeFirst()
        return comments.map { comment ->
            if (comment.slideId != slideId) return@map comment
            val place = back?.get(comment.id) ?: steps?.let { comment.placeAfter(edit, it) } ?: return@map comment
            comment.copy(
                frameIndex = place.step,
                frameCount = edit.after.beats.size,
                animation = place.animation,
                target = comment.target.copy(label = place.targetLabel),
            )
        }
    }

    /**
     * Where the comments were on [slide]. A slide read from the file is a new object, so after an
     * [external] change equal content counts too: Studio's edit was dropped for the version before it.
     */
    private fun placesOn(slide: SlideSpec, external: Boolean): Map<String, CommentPlace>? =
        (remembered.firstOrNull { it.slide === slide }
            ?: if (external) remembered.filter { it.slide == slide }.singleOrNull() else null)?.places

    private fun SlideReviewComment.place() = CommentPlace(frameIndex, animation, target.label)

    private fun SlideReviewComment.placeAfter(edit: SlideEdit, steps: List<Int>): CommentPlace {
        fun moved(step: Int) = steps[step.coerceIn(steps.indices)]
        val ref = animation ?: return CommentPlace(moved(frameIndex), null, target.label)
        val nodeId = ref.nodeId
        val buildIndex = ref.buildIndex
        val next = when (ref.kind) {
            ReviewAnimationKind.Build -> {
                val build = if (nodeId == null || buildIndex == null) {
                    null
                } else {
                    SlideStepMoves.buildPlace(edit.before, edit.after, nodeId, buildIndex)
                }
                if (build == null) {
                    ref.copy(beat = moved(ref.beat))
                } else {
                    ref.copy(buildIndex = build.index, beat = build.beat ?: moved(ref.beat))
                }
            }
            // It plays after the last step, whichever that is now.
            ReviewAnimationKind.Transition -> ref.copy(beat = edit.after.beats.lastIndex)
            ReviewAnimationKind.BuildStep -> ref.copy(beat = moved(ref.beat))
        }
        // The target of such a comment has the animation's label, and that names the step or the build's number.
        val label = if (target.label == ref.displayLabel) next.displayLabel else target.label
        return CommentPlace(next.beat, next, label)
    }

    private companion object {
        /** As many as the deck's undo steps, for undo and for redo. */
        const val MAX_REMEMBERED = 400
    }
}

/** Whether [edit] can move a comment of this store, a discarded one included. */
internal fun ReviewCommentStore.concernsComments(edit: SlideEdit): Boolean =
    (comments + trashedComments).any { it.slideId == edit.after.id && (edit.changesStepCount || it.animation != null) }

/**
 * Applies the waiting [ReviewCommentStore.pendingSlideEdits]. Must be called inside a queue transaction.
 * When the file cannot be written it throws, and the edits wait for the next transaction.
 */
internal fun ReviewCommentStore.followSlideEditsInternal() {
    val edits = pendingSlideEdits.toList()
    if (edits.isEmpty()) return
    val queue = comments.toList()
    val trash = synchronized(trashLock) { trashedComments.toList() }
    val moved = edits.fold(queue + trash) { all, edit -> stepFollower.follow(edit, all) }
    val movedQueue = moved.take(queue.size)
    val movedTrash = moved.drop(queue.size).associateBy { it.id }
    val updateTrash = {
        for (i in trashedComments.indices) movedTrash[trashedComments[i].id]?.let { trashedComments[i] = it }
    }
    if (movedQueue != queue) {
        val saved = persistCommentsInternal(movedQueue, stepsNotFollowedNotice(), trashedUpdate = updateTrash)
        if (!saved) throw IOException("Could not save the new steps of the comments")
    } else if (movedTrash.values.toList() != trash) {
        synchronized(trashLock) { Snapshot.withMutableSnapshot(updateTrash) }
    }
    repeat(edits.size) { pendingSlideEdits.poll() }
}
