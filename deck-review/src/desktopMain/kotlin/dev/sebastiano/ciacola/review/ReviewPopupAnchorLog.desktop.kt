package dev.sebastiano.ciacola.review

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import java.util.Locale

/** Where the comment composer was opened from, for the anchor log lines only. */
internal enum class ReviewComposerEntryPoint(val logName: String) {
    /** "Ask Agent…" in the stage context menu. */
    AskAgent("stage menu Ask Agent"),

    /** "Ask Agent…" on a timeline bar or beat tick. */
    TimelineAskAgent("timeline Ask Agent"),

    /** A click or a drag on the stage in Review mode. */
    ReviewClick("Review-mode click"),

    /** The pin-comment key in Review mode. */
    ReviewKey("Review-mode key"),

    /** A composer reopened with a saved draft. */
    DraftRestore("draft restore"),

    Unknown("unknown"),
}

/** Which review popup a log line is about. */
internal enum class ReviewPopupKind(val logName: String) {
    Composer("Review composer"),
    Pin("Review pin popup"),
}

/** Why the popup anchor ended up in the window's top-left corner. */
internal enum class ReviewPopupAnchorFallback {
    /** The stage or the review overlay had no bounds, so the anchor fell back to (48, 48). */
    BoundsMissing,

    /** [computePopupOffsetOutsideTarget] clamped the popup to (margin, margin). */
    PinnedToCorner,
}

/**
 * App-log lines about where the review popups (the comment composer and the selected-pin popup)
 * open. Only ids, indexes, bounds, sizes and densities are logged, never comment text.
 */
internal object ReviewPopupAnchorLog {
    private val log = CiacolaLoggers.Review

    /** Returns the fallback that placed the anchor, or `null` when it was placed normally. */
    fun fallbackFor(
        outerBoundsInRoot: Rect?,
        stageBoundsInRoot: Rect?,
        anchorPx: Offset,
        marginPx: Float,
    ): ReviewPopupAnchorFallback? = when {
        outerBoundsInRoot == null || stageBoundsInRoot == null ||
            stageBoundsInRoot.width <= 0f || stageBoundsInRoot.height <= 0f -> ReviewPopupAnchorFallback.BoundsMissing
        anchorPx == Offset(marginPx, marginPx) -> ReviewPopupAnchorFallback.PinnedToCorner
        else -> null
    }

    /** Writes one WARN line when the composer anchor used a fallback. Does nothing otherwise. */
    fun report(
        entryPoint: ReviewComposerEntryPoint,
        pending: PendingReviewSelection,
        outerBoundsInRoot: Rect?,
        stageBoundsInRoot: Rect?,
        popupSizePx: Size,
        anchorPx: Offset,
        marginPx: Float,
        windowDensity: Float,
    ) = warnOnFallback(
        kind = ReviewPopupKind.Composer,
        entry = "entry=${entryPoint.logName}, ",
        sceneIndex = pending.sceneIndex,
        frameIndex = pending.frameIndex,
        nodeId = pending.target.nodeId,
        outerBoundsInRoot = outerBoundsInRoot,
        stageBoundsInRoot = stageBoundsInRoot,
        popupSizePx = popupSizePx,
        anchorPx = anchorPx,
        marginPx = marginPx,
        windowDensity = windowDensity,
    )

    /** Writes one WARN line when the selected-pin popup anchor used a fallback. Does nothing otherwise. */
    fun reportPin(
        comment: SlideReviewComment,
        outerBoundsInRoot: Rect?,
        stageBoundsInRoot: Rect?,
        popupSizePx: Size,
        anchorPx: Offset,
        marginPx: Float,
        windowDensity: Float,
    ) = warnOnFallback(
        kind = ReviewPopupKind.Pin,
        entry = "",
        sceneIndex = comment.sceneIndex,
        frameIndex = comment.frameIndex,
        nodeId = comment.nodeId ?: comment.target.nodeId,
        outerBoundsInRoot = outerBoundsInRoot,
        stageBoundsInRoot = stageBoundsInRoot,
        popupSizePx = popupSizePx,
        anchorPx = anchorPx,
        marginPx = marginPx,
        windowDensity = windowDensity,
    )

    /**
     * Writes one INFO line when a review popup opens: where it is anchored and the densities involved.
     *
     * [windowDensity] is the density of the window on its current screen, [popupDensity] the density
     * the popup is composed with, and [slideDensity] Storyboard's scene density (`null` when unknown).
     */
    fun opened(
        kind: ReviewPopupKind,
        sceneIndex: Int,
        frameIndex: Int,
        anchorPx: Offset,
        windowDensity: Float,
        popupDensity: Float,
        slideDensity: Float?,
    ) {
        log.info(
            "{} opened. slide=#{}, build={}, anchorPx=({}, {}), windowDensity={}, popupDensity={}, slideDensity={}",
            kind.logName,
            sceneIndex + 1,
            frameIndex + 1,
            format(anchorPx.x),
            format(anchorPx.y),
            format(windowDensity),
            format(popupDensity),
            slideDensity?.let(::format) ?: "unknown",
        )
    }

    private fun warnOnFallback(
        kind: ReviewPopupKind,
        entry: String,
        sceneIndex: Int,
        frameIndex: Int,
        nodeId: String?,
        outerBoundsInRoot: Rect?,
        stageBoundsInRoot: Rect?,
        popupSizePx: Size,
        anchorPx: Offset,
        marginPx: Float,
        windowDensity: Float,
    ) {
        val fallback = fallbackFor(outerBoundsInRoot, stageBoundsInRoot, anchorPx, marginPx) ?: return
        val reason = when (fallback) {
            ReviewPopupAnchorFallback.BoundsMissing -> "fell back to (48, 48): stage or overlay bounds are missing"
            ReviewPopupAnchorFallback.PinnedToCorner -> "was pinned to the top-left margin: the popup does not fit"
        }
        log.warn(
            "{} anchor {}. {}slide=#{}, build={}, node={}, outerBoundsInRoot={}, " +
                "stageBoundsInRoot={}, popupSizePx={}, anchorPx={}, windowDensity={}",
            kind.logName,
            reason,
            entry,
            sceneIndex + 1,
            frameIndex + 1,
            nodeId ?: "none",
            format(outerBoundsInRoot),
            format(stageBoundsInRoot),
            "${format(popupSizePx.width)}x${format(popupSizePx.height)}",
            "(${format(anchorPx.x)}, ${format(anchorPx.y)})",
            format(windowDensity),
        )
    }

    private fun format(rect: Rect?): String =
        rect?.let { "[${format(it.left)}, ${format(it.top)}, ${format(it.right)}, ${format(it.bottom)}]" } ?: "null"

    private fun format(value: Float): String = String.format(Locale.ROOT, "%.1f", value)
}
