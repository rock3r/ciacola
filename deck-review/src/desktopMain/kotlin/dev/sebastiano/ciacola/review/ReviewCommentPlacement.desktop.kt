package dev.sebastiano.ciacola.review

import dev.bnorm.storyboard.Storyboard

/**
 * Where [comment] belongs in the open deck, or `null` when its slide is not in the deck any more.
 *
 * The slide's id decides. Its number is only the one it had when the comment was written, and it
 * changes when slides are added, moved, skipped or deleted before it. A comment without a slide id,
 * or a deck that does not give one, still goes by the number.
 */
internal fun SlideReviewWindow.stageIndexOf(comment: SlideReviewComment): Storyboard.Index? =
    sceneIndexOf(comment)?.let { Storyboard.Index(it, comment.frameIndex) }

/** The slide number to show for [comment]: the current one, or the original when its slide is gone. */
internal fun SlideReviewWindow.slideNumberOf(comment: SlideReviewComment): Int =
    (sceneIndexOf(comment) ?: comment.sceneIndex) + 1

private fun SlideReviewWindow.sceneIndexOf(comment: SlideReviewComment): Int? {
    val slideId = comment.slideId?.takeIf { it.isNotBlank() } ?: return comment.sceneIndex
    val idOf = slideIdProvider ?: return comment.sceneIndex
    if (idOf(comment.sceneIndex) == slideId) return comment.sceneIndex
    val slideIds = animatic.storyboard.scenes.indices.map(idOf)
    if (slideIds.all { it == null }) return comment.sceneIndex
    return slideIds.indexOf(slideId).takeIf { it >= 0 }
}
