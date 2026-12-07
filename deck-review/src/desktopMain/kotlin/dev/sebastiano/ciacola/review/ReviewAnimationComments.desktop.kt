package dev.sebastiano.ciacola.review

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Whether [this] comment gets a numbered pin on the stage. A comment about an animation gets one
 * only when the element was on stage, with bounds, when it was asked: otherwise there is no honest
 * place for the pin, and the review feed lists it instead.
 */
val SlideReviewComment.hasStagePin: Boolean
    get() = animation == null || selectionBounds != null

/**
 * "Ask Agent…" on a timeline bar or tick: opens the existing comment composer about one animation,
 * next to the timeline item that asked ([ReviewAnimationRequest.anchorBoundsInRoot]).
 *
 * The comment carries the slide and Build Step the animation starts on, and the element's id for a
 * build, as a stage comment about that element would. [stageShowsStart] is true when the stage rests
 * on that slide and Build Step now. Only then, and only for a build whose element is on stage with
 * bounds, does the composer take a stage screenshot (with the element outlined) and does the comment
 * get a stage pin. Otherwise it is sent without a screenshot, never with one of another moment.
 *
 * An open pin popup gives way; an open composer keeps its draft and this returns false.
 */
fun ReviewStageCoordinator.openComposerForAnimation(
    scope: CoroutineScope,
    request: ReviewAnimationRequest,
    stageShowsStart: Boolean,
): Boolean {
    if (isAudiencePresentingProvider() || pendingSelection != null || isExternalTextInputActiveProvider()) return false
    selectedPinCommentId = null
    composerEntryPoint = ReviewComposerEntryPoint.TimelineAskAgent
    val animation = request.animation
    val formatSize = stageFormatSize
    val nodeId = animation.nodeId?.takeIf { animation.kind == ReviewAnimationKind.Build }
    val elementBounds = if (stageShowsStart && nodeId != null) stageBoundsOfNode(nodeId) else null
    val anchor = elementBounds?.center ?: Offset(formatSize.width / 2f, formatSize.height / 2f)
    val boundsDto = elementBounds?.let(StageRectDto::fromRect)
    val target = ReviewTargetHit(
        kind = "Animation",
        label = animation.displayLabel,
        bounds = boundsDto,
        nodeId = animation.nodeId,
    )
    val current = currentSlideContextProvider()
    val sameScene = current.sceneIndex == request.sceneIndex
    val sceneTitle = if (sameScene) currentSceneTitle else ""
    val sceneHeader = if (sameScene) currentSceneHeader else ""
    val layer = activeGraphicsLayer.takeIf { elementBounds != null }
    scope.launch {
        val bitmap = layer?.let { runCatching { it.toImageBitmap() }.getOrNull() }
        pendingSelection = PendingReviewSelection(
            sceneIndex = request.sceneIndex,
            frameIndex = request.frameIndex,
            sceneCount = current.sceneCount,
            frameCount = frameCountProvider(request.sceneIndex).coerceAtLeast(request.frameIndex + 1),
            sceneTitle = sceneTitle,
            stageX = anchor.x,
            stageY = anchor.y,
            selectionBounds = boundsDto,
            target = target,
            sceneHeader = sceneHeader,
            stageFormatSize = formatSize,
            capturedBitmap = bitmap,
            animation = animation,
            anchorBoundsInRoot = request.anchorBoundsInRoot,
            anchorWindowToken = request.anchorWindowToken,
        )
    }
    return true
}

/** Where [nodeId] draws on stage now, or null when it is off stage, hidden or not drawn. */
private fun ReviewStageCoordinator.stageBoundsOfNode(nodeId: String): Rect? {
    if (nodeId in offStageNodeIdsProvider()) return null
    val registered = snapshotRegisteredTargets().firstOrNull { it.nodeId == nodeId }?.stageBounds
    return (registered ?: fallbackNodeBoundsResolver?.invoke(nodeId))?.takeIf { it.width > 0f && it.height > 0f }
}

/**
 * The composer's target rectangle in the review overlay, when [pending] asks to open next to a
 * timeline item in the overlay's own window; null to place it next to the stage target as usual.
 */
internal fun timelineAnchorInOverlay(
    pending: PendingReviewSelection,
    outerBoundsInRoot: Rect?,
    overlayWindowToken: Any?,
): Rect? {
    val anchor = pending.anchorBoundsInRoot ?: return null
    val outer = outerBoundsInRoot ?: return null
    if (pending.anchorWindowToken == null || pending.anchorWindowToken !== overlayWindowToken) return null
    if (anchor.width <= 0f && anchor.height <= 0f) return null
    val local = anchor.translate(-outer.left, -outer.top)
    // An anchor outside the overlay (a stale layout) would pin the composer to a corner instead.
    return local.takeIf { it.overlaps(Rect(0f, 0f, outer.width, outer.height)) }
}

/**
 * The lines of the agent message that say which animation a comment is about, so the agent edits
 * exactly that entry of the `.deck.json`. Each line starts with two spaces, like the rest of the
 * comment's block.
 */
internal fun animationPromptLines(animation: ReviewAnimationRef): List<String> = buildList {
    val what = when (animation.kind) {
        ReviewAnimationKind.Build -> "build (an element's animation)"
        ReviewAnimationKind.Transition -> "slide transition"
        ReviewAnimationKind.BuildStep -> "Build Step"
    }
    add("  Animation: this comment is about one $what, asked from the timeline: ${animation.displayLabel}")
    add("  Animation location in the deck file: `${animation.deckPath}`")
    add(
        buildString {
            append("  Animation ids: slideId=${animation.slideId}")
            animation.nodeId?.let { append(", nodeId=$it") }
            animation.buildIndex?.let { append(", buildIndex=$it (0-based)") }
            animation.buildId?.let { append(", buildId=$it") }
            animation.toSlideId?.let { append(", toSlideId=$it") }
            append(", starts on beatIndex=${animation.beat} (0-based)")
        },
    )
    if (animation.summary.isNotBlank()) add("  Animation as the timeline showed it: ${animation.summary}")
    when (animation.kind) {
        ReviewAnimationKind.Build -> add(
            "  Edit that build entry (find the node by id, it can be nested in a container). " +
                "Change other builds only if the feedback asks for it.",
        )
        ReviewAnimationKind.Transition -> add("  Edit the `transition` of slide ${animation.slideId}.")
        ReviewAnimationKind.BuildStep -> add("  The feedback is about the animations that start on this Build Step.")
    }
}

/** The review feed's one-line description of what [comment] is about. */
internal fun reviewFeedTargetCaption(comment: SlideReviewComment, indexNumber: Int): String = buildString {
    val animation = comment.animation
    if (animation != null) {
        append("#$indexNumber · ")
        if (animation.kind == ReviewAnimationKind.BuildStep) {
            append(animation.displayLabel)
        } else {
            append("Build ${comment.frameIndex + 1} · Animation: ${animation.displayLabel}")
        }
    } else {
        append("#$indexNumber · Build ${comment.frameIndex + 1} · ${comment.target.kind}")
        if (comment.target.textSnippet.isNotBlank()) append(" · “${comment.target.textSnippet}”")
    }
}
