package dev.sebastiano.ciacola.review

import dev.bnorm.storyboard.Storyboard

/**
 * Where [comment] belongs in the open deck, or `null` when its slide is not in the deck any more.
 *
 * The slide's id decides. Its number is only the one it had when the comment was written, and it
 * changes when slides are added, moved, skipped or deleted before it. A comment without a slide id,
 * or a deck that does not give one, still goes by the number.
 *
 * A slide can lose steps after the comment was written. Its comments then belong to its last step.
 */
internal fun SlideReviewWindow.stageIndexOf(comment: SlideReviewComment): Storyboard.Index? {
    val sceneIndex = sceneIndexOf(comment) ?: return null
    val lastFrame = animatic.storyboard.scenes.getOrNull(sceneIndex)?.frames?.lastIndex?.takeIf { it >= 0 }
    return Storyboard.Index(sceneIndex, comment.frameIndex.coerceAtMost(lastFrame ?: comment.frameIndex))
}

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

/** The place of a comment's slide in the open deck. [number] is null when the deck does not show the slide. */
internal data class CurrentSlide(val number: Int?, val count: Int)

/** Where the slide of [comment] is now, or null when only the number saved with the comment is known. */
internal fun SlideReviewWindow.currentSlideOf(comment: SlideReviewComment): CurrentSlide? {
    val idOf = slideIdProvider ?: return null
    if (comment.slideId.isNullOrBlank()) return null
    val slides = animatic.storyboard.scenes.indices
    if (slides.all { idOf(it) == null }) return null
    return CurrentSlide(number = sceneIndexOf(comment)?.plus(1), count = slides.count())
}
