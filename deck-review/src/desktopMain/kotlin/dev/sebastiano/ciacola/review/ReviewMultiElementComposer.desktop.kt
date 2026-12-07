package dev.sebastiano.ciacola.review

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * "Ask Agent…" about the stage selection: opens one comment composer about every element in
 * [nodeIds], primary first. One id (or none, for the slide) behaves exactly like
 * [ReviewStageCoordinator.openComposerForElement].
 *
 * With several ids, the first one is the comment's primary [PendingReviewSelection.target] and
 * the others go to [PendingReviewSelection.additionalTargets]. The selection bounds are the union
 * of the elements that are on stage with bounds, and the pin sits at the centre of that union (the
 * slide centre when none has bounds). This never changes the editor's element selection.
 *
 * An open pin popup gives way; an open composer keeps its draft and this returns false.
 */
fun ReviewStageCoordinator.openComposerForElements(scope: CoroutineScope, nodeIds: List<String>): Boolean {
    val ids = nodeIds.filter(String::isNotBlank).distinct()
    if (ids.size <= 1) return openComposerForElement(scope, ids.firstOrNull())
    if (pendingSelection != null || isAudiencePresentingProvider() || isExternalTextInputActiveProvider()) return false
    selectedPinCommentId = null
    composerEntryPoint = ReviewComposerEntryPoint.AskAgent

    val hits = multiElementTargets(ids)
    val union = unionOfBounds(hits.mapNotNull { it.bounds?.toRect() })
    val formatSize = stageFormatSize
    val anchor = union?.center ?: Offset(formatSize.width / 2f, formatSize.height / 2f)
    val slide = currentSlideContextProvider()
    val sceneTitle = currentSceneTitle
    val sceneHeader = currentSceneHeader
    val layer = activeGraphicsLayer
    scope.launch {
        val bitmap = layer?.let { runCatching { it.toImageBitmap() }.getOrNull() }
        pendingSelection = PendingReviewSelection(
            sceneIndex = slide.sceneIndex,
            frameIndex = slide.frameIndex,
            sceneCount = slide.sceneCount,
            frameCount = slide.frameCount,
            sceneTitle = sceneTitle,
            stageX = anchor.x,
            stageY = anchor.y,
            selectionBounds = union?.let(StageRectDto::fromRect),
            target = hits.first(),
            sceneHeader = sceneHeader,
            stageFormatSize = formatSize,
            capturedBitmap = bitmap,
            additionalTargets = hits.drop(1),
        )
    }
    return true
}

/**
 * One target per id, in order. Each takes its kind, label and text from the review target the
 * renderer registered for that node, and its bounds from where the node draws now. A node that is
 * off stage, hidden or not drawn keeps its id with no bounds.
 */
internal fun ReviewStageCoordinator.multiElementTargets(ids: List<String>): List<ReviewTargetHit> {
    val offStage = offStageNodeIdsProvider()
    val registered = snapshotRegisteredTargets().withoutOffStage(offStage) { it.nodeId }
    return ids.map { id ->
        val entry = registered.firstOrNull { it.nodeId == id }
        val bounds = entry?.stageBounds
            ?: fallbackNodeBoundsResolver?.invoke(id)?.takeIf { id !in offStage }
        ReviewTargetHit(
            kind = entry?.kind ?: "Element",
            label = entry?.label?.takeIf(String::isNotBlank) ?: id,
            textSnippet = entry?.textSnippet.orEmpty(),
            bounds = bounds?.takeIf { it.width > 0f && it.height > 0f }?.let(StageRectDto::fromRect),
            nodeId = id,
        )
    }
}

/** The smallest rectangle around every rect in [rects], or null when there are none. */
internal fun unionOfBounds(rects: List<Rect>): Rect? = rects.reduceOrNull { a, b ->
    Rect(minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom))
}

/** Every element the pending composer is about: the primary target first, then the others. */
val PendingReviewSelection.allTargets: List<ReviewTargetHit>
    get() = listOf(target) + additionalTargets

/**
 * The rectangles to outline for [pending], on stage and in the screenshot: one per element with
 * bounds when the composer is about several elements, otherwise the selection bounds.
 */
internal fun highlightRectsFor(pending: PendingReviewSelection): List<StageRectDto> =
    if (pending.additionalTargets.isNotEmpty()) {
        pending.allTargets.mapNotNull { it.bounds }
    } else {
        listOfNotNull(pending.selectionBounds)
    }

/** The composer header's target caption: the target's kind, or "3 elements" for several. */
internal fun composerTargetKind(pending: PendingReviewSelection): String =
    if (pending.additionalTargets.isNotEmpty()) "${pending.allTargets.size} elements" else pending.target.kind

/**
 * The quote under the composer header: the clicked word, the element's text or its label, or for
 * several elements their names, such as "Title, Subtitle, +1".
 */
internal fun composerQuotePreview(pending: PendingReviewSelection): String =
    if (pending.additionalTargets.isNotEmpty()) {
        multiTargetNames(pending.allTargets)
    } else {
        pending.target.clickedToken.ifBlank { pending.target.textSnippet.ifBlank { pending.target.label } }
    }

/**
 * The lines of the agent message that list every element a multi-element comment is about, each
 * with its node id and where it lives in the `.deck.json`, so the agent edits all of them. Empty
 * for a comment about one element. Each line starts with two spaces, like the rest of the block.
 */
internal fun multiElementPromptLines(comment: SlideReviewComment): List<String> {
    if (!comment.isMultiElement) return emptyList()
    val targets = comment.allTargets
    return buildList {
        add("  Selected elements: this comment is about all ${targets.size} elements below. Apply the feedback to each of them.")
        targets.forEachIndexed { index, hit ->
            add(
                buildString {
                    append("    ${index + 1}. [${hit.kind}] ${hit.label}")
                    val id = hit.nodeId?.takeIf(String::isNotBlank)
                    if (id != null) {
                        append(" (nodeId=$id) at `").append(elementDeckPath(comment.slideId, id)).append("`")
                    }
                    hit.bounds?.let { b ->
                        append(" · Bounds: [${b.left.toInt()}, ${b.top.toInt()} -> ${b.right.toInt()}, ${b.bottom.toInt()}]")
                    }
                },
            )
        }
    }
}
