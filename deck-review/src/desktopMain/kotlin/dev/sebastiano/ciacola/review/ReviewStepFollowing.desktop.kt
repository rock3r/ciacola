package dev.sebastiano.ciacola.review

import androidx.compose.runtime.snapshots.Snapshot
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.NodeKeyEdits
import dev.sebastiano.ciacola.document.NodeRename
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SlideStepMoves
import java.io.IOException

/**
 * One slide before and after a committed change. [external] is true when Studio did not make the change.
 * [rename] is set when the change only gave an element that this slide shows another id.
 */
internal class SlideEdit(val before: SlideSpec, val after: SlideSpec, val external: Boolean, val rename: NodeRename? = null) {
    val changesStepCount: Boolean get() = before.beats.size != after.beats.size

    /** The title that [comment] keeps after this edit: the slide's new one when the comment has the old one. */
    fun retitled(comment: SlideReviewComment): SlideReviewComment {
        val old = before.titleInComments
        val new = after.titleInComments
        if (old == new) return comment
        fun titleOf(saved: String) = if (saved == old) new else saved
        return comment.copy(sceneTitle = titleOf(comment.sceneTitle), sceneHeader = titleOf(comment.sceneHeader))
    }
}

/** What the stage calls the slide, which a new comment keeps: its title, or its id without one. */
private val SlideSpec.titleInComments: String get() = title?.takeIf { it.isNotBlank() } ?: id

/**
 * The slide that has the element of this comment. It is not always [SlideReviewComment.slideId]: a comment on a
 * slide transition is on the slide that it leaves, but its element can be on the slide that it leads to.
 */
private val SlideReviewComment.elementSlideId: String? get() = animation?.nodeSlideId ?: slideId

/** The slides that are in both documents and that the change touched. */
internal fun slideEditsOf(before: DeckDocument, after: DeckDocument, external: Boolean): List<SlideEdit> {
    val old = before.slides.associateBy { it.id }
    val rename = NodeKeyEdits.renameBetween(before, after)
    return after.slides.mapNotNull { slide ->
        val was = old[slide.id]?.takeIf { it !== slide } ?: return@mapNotNull null
        SlideEdit(was, slide, external, rename?.takeIf { slide.id in it.slideIds })
    }
}

/** The parts of a comment that depend on its step, on its animation's place or on the ids of its elements. */
private data class CommentPlace(
    val step: Int,
    val animation: ReviewAnimationRef?,
    val target: ReviewTargetHit,
    val nodeId: String?,
    val additionalTargets: List<ReviewTargetHit>,
)

/**
 * Moves comments with their Build Step and their animation, and with their elements when those get a new id.
 * The slide's title in a comment changes with the title of the slide.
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
        val here = comments.filter { it.slideId == slideId || it.elementSlideId == slideId }
        if (here.isEmpty()) return comments
        val back = placesOn(edit.after, edit.external)
        val steps = if (edit.external) null else SlideStepMoves.steps(edit.before, edit.after)
        remembered.removeAll { it.slide === edit.before }
        remembered.addLast(Remembered(edit.before, here.associate { it.id to it.place() }))
        while (remembered.size > MAX_REMEMBERED) remembered.removeFirst()
        return comments.map { saved ->
            val hasElement = saved.elementSlideId == slideId
            if (saved.slideId != slideId) {
                if (!hasElement) return@map saved
                // The comment is on another slide, so only the id of its element can change here.
                val place = back?.get(saved.id) ?: edit.rename?.let { saved.place().renamed(it) }
                return@map if (place == null) saved else saved.withElementsOf(place)
            }
            val comment = edit.retitled(saved)
            val place = back?.get(comment.id)
                ?: edit.rename?.takeIf { hasElement }?.let { comment.place().renamed(it) }
                ?: steps?.let { comment.placeAfter(edit, it) }
                ?: return@map comment
            val moved = comment.copy(
                frameIndex = place.step,
                frameCount = edit.after.beats.size,
                animation = place.animation,
                target = place.target,
                nodeId = place.nodeId,
                additionalTargets = place.additionalTargets,
            )
            // The ids of an element on another slide change only with that slide.
            if (hasElement) moved else moved.withElementsOf(comment.place())
        }
    }

    /** This comment, on the step that it is on, with the elements of [place]. */
    private fun SlideReviewComment.withElementsOf(place: CommentPlace) = copy(
        animation = animation?.copy(nodeId = place.animation?.nodeId),
        target = place.target,
        nodeId = place.nodeId,
        additionalTargets = place.additionalTargets,
    )

    /**
     * Where the comments were on [slide]. A slide read from the file is a new object, so after an
     * [external] change equal content counts too: Studio's edit was dropped for the version before it.
     */
    private fun placesOn(slide: SlideSpec, external: Boolean): Map<String, CommentPlace>? =
        (remembered.firstOrNull { it.slide === slide }
            ?: if (external) remembered.filter { it.slide == slide }.singleOrNull() else null)?.places

    private fun SlideReviewComment.place() = CommentPlace(frameIndex, animation, target, nodeId, additionalTargets)

    /** This place with the new id of the element. A rename leaves the steps and the builds as they are. */
    private fun CommentPlace.renamed(rename: NodeRename): CommentPlace {
        fun idOf(id: String?) = if (id == rename.from) rename.to else id
        val nextAnimation = animation?.let { it.copy(nodeId = idOf(it.nodeId)) }
        fun hit(target: ReviewTargetHit): ReviewTargetHit {
            if (target.nodeId != rename.from) return target
            val label = when {
                animation != null && target.label == animation.displayLabel -> nextAnimation?.displayLabel ?: target.label
                // An element that has no name and no text is called by its id.
                target.label == rename.from && target.textSnippet.isBlank() -> rename.to
                else -> target.label
            }
            return target.copy(nodeId = rename.to, label = label)
        }
        return copy(
            animation = nextAnimation,
            target = hit(target),
            nodeId = idOf(nodeId),
            additionalTargets = additionalTargets.map(::hit),
        )
    }

    private fun SlideReviewComment.placeAfter(edit: SlideEdit, steps: List<Int>): CommentPlace {
        fun moved(step: Int) = steps[step.coerceIn(steps.indices)]
        val ref = animation ?: return place().copy(step = moved(frameIndex))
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
        return place().copy(step = next.beat, animation = next, target = target.copy(label = label))
    }

    private companion object {
        /** As many as the deck's undo steps, for undo and for redo. */
        const val MAX_REMEMBERED = 400
    }
}

/** Whether [edit] can move a comment of this store, a discarded one included. */
internal fun ReviewCommentStore.concernsComments(edit: SlideEdit): Boolean =
    (comments + trashedComments).any {
        if (it.slideId == edit.after.id) {
            edit.changesStepCount || edit.rename != null || it.animation != null || edit.retitled(it) != it
        } else {
            it.elementSlideId == edit.after.id
        }
    }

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
        if (!saved) throw IOException("Could not save the new places of the comments")
    } else if (movedTrash.values.toList() != trash) {
        synchronized(trashLock) { Snapshot.withMutableSnapshot(updateTrash) }
    }
    repeat(edits.size) { pendingSlideEdits.poll() }
}
