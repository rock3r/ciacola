package dev.sebastiano.ciacola.review

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import dev.sebastiano.ciacola.document.beatDisplayName
import kotlin.math.max
import kotlin.math.min
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class ReviewCommentStatus {
    @SerialName("queued") Queued,
    @SerialName("applying") Applying,
    @SerialName("applied") Applied,
    @SerialName("failed") Failed,
}

@Serializable
data class StageRectDto(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)

    fun toRect(): Rect = Rect(left, top, right, bottom)

    companion object {
        fun fromRect(rect: Rect): StageRectDto = StageRectDto(
            left = min(rect.left, rect.right),
            top = min(rect.top, rect.bottom),
            right = max(rect.left, rect.right),
            bottom = max(rect.top, rect.bottom),
        )
    }
}

@Serializable
data class ReviewTargetHit(
    val kind: String,
    val label: String,
    val textSnippet: String = "",
    val clickedToken: String = "",
    val bounds: StageRectDto? = null,
    val nodeId: String? = null,
)

@Serializable
data class SlideReviewComment(
    val id: String,
    val sceneIndex: Int,
    val frameIndex: Int,
    val sceneCount: Int,
    val frameCount: Int,
    val sceneTitle: String = "",
    val sceneHeader: String = "",
    val themePreset: String = "StageDark",
    val stageX: Float,
    val stageY: Float,
    val selectionBounds: StageRectDto? = null,
    val target: ReviewTargetHit,
    val note: String,
    val status: ReviewCommentStatus = ReviewCommentStatus.Applying,
    val resolution: String = "",
    val screenshotPath: String? = null,
    val deliveryError: String? = null,
    val createdAt: String,
    val deckId: String? = null,
    val deckFilePath: String? = null,
    val slideId: String? = null,
    val nodeId: String? = null,
    /** The animation the comment is about, when it was asked from the timeline; null for stage comments. */
    val animation: ReviewAnimationRef? = null,
    /**
     * The other elements the comment is about, when the author asked about several selected
     * elements at once. [target] and [nodeId] stay the primary element, so readers that know only
     * one target still work. Empty for a comment about one element or the slide.
     */
    val additionalTargets: List<ReviewTargetHit> = emptyList(),
    /**
     * The size of the deck's stage when the comment was made. [stageX], [stageY] and every bounds are
     * in its units. Null in comments saved before the size was kept.
     */
    val stageWidth: Int? = null,
    val stageHeight: Int? = null,
)

/** Every element the comment is about: [SlideReviewComment.target] first, then the others. */
val SlideReviewComment.allTargets: List<ReviewTargetHit>
    get() = listOf(target) + additionalTargets

/** Whether the comment is about more than one element. */
val SlideReviewComment.isMultiElement: Boolean
    get() = additionalTargets.isNotEmpty()

/** The node ids of every element the comment is about, primary first, without duplicates. */
val SlideReviewComment.allNodeIds: List<String>
    get() = buildList {
        (nodeId ?: target.nodeId)?.takeIf(String::isNotBlank)?.let(::add)
        additionalTargets.mapNotNullTo(this) { it.nodeId?.takeIf(String::isNotBlank) }
    }.distinct()

/**
 * A short caption for several targets, such as "3 elements: Title, Subtitle, +1". It names at most
 * [maxNames] elements and counts the rest. Each name is cut to [maxNameChars] characters.
 */
fun multiTargetCaption(targets: List<ReviewTargetHit>, maxNames: Int = 2, maxNameChars: Int = 24): String =
    "${targets.size} elements: " + multiTargetNames(targets, maxNames, maxNameChars)

/** The names part of [multiTargetCaption], such as "Title, Subtitle, +1". */
fun multiTargetNames(targets: List<ReviewTargetHit>, maxNames: Int = 2, maxNameChars: Int = 24): String {
    val names = targets.take(maxNames).map { hit ->
        val name = hit.label.lineSequence().firstOrNull().orEmpty().trim().ifBlank { hit.nodeId ?: hit.kind }
        if (name.length > maxNameChars) name.take(maxNameChars - 1).trimEnd() + "\u2026" else name
    }
    val rest = targets.size - names.size
    return (if (rest > 0) names + "+$rest" else names).joinToString(", ")
}

/** Where element [nodeId] lives in the `.deck.json`, for example `slides[id="s1"].nodes[id="s1:title"]`. */
fun elementDeckPath(slideId: String?, nodeId: String): String =
    "slides[id=\"${slideId ?: "?"}\"].nodes[id=\"$nodeId\"]"

/** What kind of timeline item a [ReviewAnimationRef] points at. */
@Serializable
enum class ReviewAnimationKind {
    /** One entry of `slides[].nodes[].builds[]`. */
    @SerialName("build") Build,

    /** A slide's `transition`, which plays when leaving that slide. */
    @SerialName("transition") Transition,

    /** One entry of `slides[].beats[]` (a Build Step). */
    @SerialName("buildStep") BuildStep,
}

/**
 * The animation a review comment is about, precise enough to find it in the `.deck.json`:
 * [slideId], then [nodeId] and [buildIndex] for a build (`nodes[id=nodeId].builds[buildIndex]`,
 * nodes can be nested in containers), the slide's `transition` for a transition, or `beats[beat]`
 * for a Build Step.
 *
 * [summary] is a short description of the animation as the timeline showed it (kind, effect,
 * delay, duration and easing). The deck file stays the source of truth.
 */
@Serializable
data class ReviewAnimationRef(
    val kind: ReviewAnimationKind = ReviewAnimationKind.Build,
    val slideId: String,
    val nodeId: String? = null,
    val buildIndex: Int? = null,
    val buildId: String? = null,
    /** The 0-based Build Step the animation starts on. */
    val beat: Int = 0,
    /** The element's name as the timeline shows it, for the review feed. */
    val elementLabel: String = "",
    val summary: String = "",
    /** For a transition: the slide it leads to. */
    val toSlideId: String? = null,
    /**
     * For a transition: the slide that has [nodeId]. An element that moves or arrives is named by its id
     * on the slide that the transition leads to, and that slide can use other ids. Null when [slideId] has
     * it, and in comments saved before this was kept.
     */
    val nodeSlideId: String? = null,
) {
    /**
     * A short label for the feed and the composer, such as "Title · animation 2" (the element's
     * second animation, `builds[1]`).
     */
    val displayLabel: String
        get() = when (kind) {
            ReviewAnimationKind.Build -> buildString {
                append(elementLabel.ifBlank { nodeId ?: "Element" })
                if (buildIndex != null) append(" · animation ").append(buildIndex + 1)
            }
            ReviewAnimationKind.Transition -> buildString {
                append("Transition")
                if (elementLabel.isNotBlank()) append(" · ").append(elementLabel)
            }
            ReviewAnimationKind.BuildStep -> beatDisplayName(beat)
        }

    /**
     * Where the animation lives in the `.deck.json`, for example
     * `slides[id="s1"].nodes[id="s1:title"].builds[1]`. Nodes may sit inside containers, so the node
     * is named by id, not by position.
     */
    val deckPath: String
        get() = when (kind) {
            ReviewAnimationKind.Build -> buildString {
                append("slides[id=\"").append(slideId).append("\"]")
                append(".nodes[id=\"").append(nodeId ?: "?").append("\"]")
                append(".builds[").append(buildIndex ?: "?").append("]")
            }
            ReviewAnimationKind.Transition -> "slides[id=\"$slideId\"].transition"
            ReviewAnimationKind.BuildStep -> "slides[id=\"$slideId\"].beats[$beat]"
        }
}

@Serializable
data class ReviewConfig(
    val conversationId: String = "",
    val agentApiBin: String = "",
    val gradleTaskHint: String = ":deck:reload",
)

data class RegisteredTargetSnapshot(
    val id: Any,
    val kind: String,
    val label: String,
    val textSnippet: String,
    val isContainer: Boolean,
    val stageBounds: Rect,
    val nodeId: String? = null,
)

private const val MIN_REGION_DRAG_PX = 48f
private const val MAX_SNIPPET_CHARS = 1_200

fun normalizeDragRect(start: Offset, end: Offset): Rect = Rect(
    left = min(start.x, end.x),
    top = min(start.y, end.y),
    right = max(start.x, end.x),
    bottom = max(start.y, end.y),
)

fun clampStagePoint(point: Offset, stageSize: IntSize): Offset {
    val maxW = stageSize.width.toFloat().coerceAtLeast(1f)
    val maxH = stageSize.height.toFloat().coerceAtLeast(1f)
    return Offset(
        x = point.x.coerceIn(0f, maxW),
        y = point.y.coerceIn(0f, maxH),
    )
}

fun clampStageRect(rect: Rect, stageSize: IntSize): Rect {
    val maxW = stageSize.width.toFloat().coerceAtLeast(1f)
    val maxH = stageSize.height.toFloat().coerceAtLeast(1f)
    val left = rect.left.coerceIn(0f, maxW)
    val top = rect.top.coerceIn(0f, maxH)
    val right = rect.right.coerceIn(left, maxW)
    val bottom = rect.bottom.coerceIn(top, maxH)
    return Rect(left, top, right, bottom)
}

/** 1-based global display number shared between Stage pins and ReviewWindow cards. */
fun reviewDisplayNumber(allComments: List<SlideReviewComment>, commentId: String): Int =
    (allComments.indexOfFirst { it.id == commentId } + 1).coerceAtLeast(1)

fun isSignificantDrag(rect: Rect): Boolean =
    rect.width >= MIN_REGION_DRAG_PX || rect.height >= MIN_REGION_DRAG_PX

fun resolveBestReviewHit(
    stagePoint: Offset,
    dragRect: Rect? = null,
    registeredTargets: List<RegisteredTargetSnapshot>,
    semanticsHits: List<ReviewTargetHit> = emptyList(),
): ReviewTargetHit {
    if (dragRect != null && isSignificantDrag(dragRect)) {
        val norm = Rect(
            left = min(dragRect.left, dragRect.right),
            top = min(dragRect.top, dragRect.bottom),
            right = max(dragRect.left, dragRect.right),
            bottom = max(dragRect.top, dragRect.bottom),
        )
        val matchingRegistered = registeredTargets
            .filter { it.kind != "Frame" && it.stageBounds.overlaps(norm) }
            .sortedBy { it.stageBounds.top * 10_000f + it.stageBounds.left }
        val matchingSemantics = semanticsHits.filter { hit ->
            val rect = hit.bounds?.toRect() ?: return@filter false
            rect.overlaps(norm)
        }

        val combinedSnippets = buildList {
            matchingRegistered.forEach { t ->
                val text = t.textSnippet.ifBlank { t.label }.trim()
                if (text.isNotEmpty()) add(text)
            }
            matchingSemantics.forEach { s ->
                val text = s.textSnippet.ifBlank { s.label }.trim()
                if (text.isNotEmpty() && none { existing -> existing.contains(text) }) {
                    add(text)
                }
            }
        }.joinToString(" · ").take(MAX_SNIPPET_CHARS)

        val primaryLabels = matchingRegistered.map { "${it.kind}: ${it.label}" }.distinct().take(3)
        val regionLabel = if (primaryLabels.isNotEmpty()) {
            "Region (${norm.width.toInt()}×${norm.height.toInt()}) · ${primaryLabels.joinToString(", ")}"
        } else {
            "Selected region (${norm.width.toInt()}×${norm.height.toInt()})"
        }
        val matchedNodeIds = matchingRegistered.mapNotNull { it.nodeId?.takeIf(String::isNotBlank) }.distinct()
        val semanticNodeIds = matchingSemantics.mapNotNull { it.nodeId?.takeIf(String::isNotBlank) }.distinct()
        val resolvedRegionNodeId = when {
            matchedNodeIds.size == 1 -> matchedNodeIds.single()
            matchedNodeIds.size > 1 -> null
            semanticNodeIds.size == 1 -> semanticNodeIds.single()
            else -> null
        }
        return ReviewTargetHit(
            kind = "Region",
            label = regionLabel,
            textSnippet = combinedSnippets,
            bounds = StageRectDto.fromRect(norm),
            nodeId = resolvedRegionNodeId,
        )
    }

    val containingRegistered = registeredTargets.filter {
        it.stageBounds.width > 0f && it.stageBounds.height > 0f && it.stageBounds.contains(stagePoint)
    }
    val bestLeafRegistered = containingRegistered
        .filter { !it.isContainer && it.kind != "Frame" }
        .minByOrNull { it.stageBounds.width * it.stageBounds.height }
    val bestContainerRegistered = containingRegistered
        .filter { it.isContainer && it.kind != "Frame" }
        .minByOrNull { it.stageBounds.width * it.stageBounds.height }
    val chosenRegistered = bestLeafRegistered ?: bestContainerRegistered
    val enclosingNodeId = containingRegistered
        .filter { it.nodeId != null }
        .minByOrNull { it.stageBounds.width * it.stageBounds.height }
        ?.nodeId

    val bestSemantics = semanticsHits
        .filter { hit ->
            val rect = hit.bounds?.toRect() ?: return@filter false
            rect.width > 0f && rect.height > 0f && rect.contains(stagePoint) &&
                (hit.textSnippet.isNotBlank() || hit.label.isNotBlank())
        }
        .minByOrNull { hit ->
            val b = hit.bounds!!
            b.width * b.height
        }

    if (chosenRegistered != null && bestSemantics != null) {
        val fullSnippet = chosenRegistered.textSnippet.ifBlank { bestSemantics.textSnippet }
            .take(MAX_SNIPPET_CHARS)
        val token = bestSemantics.textSnippet.trim().takeIf {
            it.isNotEmpty() && it != fullSnippet
        }.orEmpty()
        return ReviewTargetHit(
            kind = chosenRegistered.kind,
            label = chosenRegistered.label,
            textSnippet = fullSnippet,
            clickedToken = token,
            bounds = StageRectDto.fromRect(chosenRegistered.stageBounds),
            nodeId = chosenRegistered.nodeId ?: enclosingNodeId ?: bestSemantics.nodeId,
        )
    }

    if (chosenRegistered != null) {
        return ReviewTargetHit(
            kind = chosenRegistered.kind,
            label = chosenRegistered.label,
            textSnippet = chosenRegistered.textSnippet.take(MAX_SNIPPET_CHARS),
            bounds = StageRectDto.fromRect(chosenRegistered.stageBounds),
            nodeId = chosenRegistered.nodeId ?: enclosingNodeId,
        )
    }

    if (bestSemantics != null) {
        return bestSemantics.copy(
            textSnippet = bestSemantics.textSnippet.take(MAX_SNIPPET_CHARS),
            nodeId = bestSemantics.nodeId ?: enclosingNodeId,
        )
    }

    return ReviewTargetHit(
        kind = "Stage",
        label = "Slide background",
        bounds = StageRectDto(
            left = (stagePoint.x - 24f).coerceAtLeast(0f),
            top = (stagePoint.y - 24f).coerceAtLeast(0f),
            right = stagePoint.x + 24f,
            bottom = stagePoint.y + 24f,
        ),
    )
}
