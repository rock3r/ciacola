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

/** Whether the open deck shows the slide of [comment], so "Go to slide" has somewhere to go. */
internal fun SlideReviewWindow.canGoTo(comment: SlideReviewComment): Boolean =
    stageIndexOf(comment)?.let { it in animatic.storyboard.indices } == true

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

/** The Build Step number to show for [comment]: the one [stageIndexOf] goes to, or the original when its slide is gone. */
internal fun SlideReviewWindow.stepNumberOf(comment: SlideReviewComment): Int =
    (stageIndexOf(comment)?.frameIndex ?: comment.frameIndex) + 1

/**
 * The place of a comment's slide in the open deck. [number] is null when the deck does not show the slide.
 *
 * [stepCount] is how many Build Steps the slide has now, or null when the deck does not show the slide.
 */
internal data class CurrentSlide(val number: Int?, val count: Int, val stepCount: Int? = null)

/** Where the slide of [comment] is now, or null when only the number saved with the comment is known. */
internal fun SlideReviewWindow.currentSlideOf(comment: SlideReviewComment): CurrentSlide? {
    val idOf = slideIdProvider ?: return null
    if (comment.slideId.isNullOrBlank()) return null
    val slides = animatic.storyboard.scenes.indices
    if (slides.all { idOf(it) == null }) return null
    val sceneIndex = sceneIndexOf(comment)
    return CurrentSlide(
        number = sceneIndex?.plus(1),
        count = slides.count(),
        stepCount = sceneIndex?.let { animatic.storyboard.scenes.getOrNull(it)?.frames?.size }?.takeIf { it > 0 },
    )
}

/**
 * The Build Step part of a comment's line in the agent's message.
 *
 * A change outside Studio, such as the agent's own edit, does not move the saved step. The slide can then
 * have more or fewer steps than the comment says, so the numbers come from the deck, as in the panel.
 */
internal fun stepPromptText(comment: SlideReviewComment, current: CurrentSlide?): String {
    val saved = "Beat ${comment.frameIndex + 1}/${comment.frameCount}"
    val count = current?.stepCount ?: return "$saved (beatIndex=${comment.frameIndex})"
    val step = comment.frameIndex.coerceAtMost(count - 1)
    val now = "Beat ${step + 1}/$count (beatIndex=$step)"
    return if (step == comment.frameIndex) now else "$now, was $saved before the slide lost steps"
}
