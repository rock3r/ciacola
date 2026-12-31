package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.MagicMoveUnmatchedTiming
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.TrackKind

/**
 * Whether playback uses a start that is set on this bar. A drag of one bar, a drag of several, the
 * bar's cursor and the Elements table all ask this, so none of them offers a start that never plays.
 *
 * Not for a loop bar, which the timeline never moves. And not for two kinds of unmatched Magic Move
 * bars: one that its container carries ([isCarriedByContainer]), and any on a transition that cuts
 * unmatched objects, where the cut sets the time.
 */
internal fun DocumentTimelineTrackRef.takesOwnStart(doc: DeckDocument, themeName: String?): Boolean = when (this) {
    is DocumentTimelineTrackRef.LoopTrackBar -> false
    is DocumentTimelineTrackRef.TransitionTrackBar -> !isUnmatchedObject ||
        (!isCarriedByContainer(doc) && MagicMoveElementEdits.effectiveTransition(doc, themeName, fromSlideId)?.fadeUnmatched != false)
    else -> true
}

/** Whether a length can be set on this bar alone: [hasEditableLength], and no container carries it. */
internal fun DocumentTimelineTrackRef.takesOwnLength(doc: DeckDocument): Boolean = hasEditableLength && !isCarriedByContainer(doc)

/**
 * Whether this is the exit or enter bar of a nested object. Playback draws the object with its
 * unmatched top-level container and never reads the object's own track
 * ([MagicMoveUnmatchedTiming.playsOwnMotion]). The planner copies the container's track for it.
 *
 * An object that only one slide has, in a container that travels, has no bar: the planner leaves it
 * out, and the container fades it with its own move, or with the transition's exit or enter phase
 * when that is set.
 */
internal fun DocumentTimelineTrackRef.isCarriedByContainer(doc: DeckDocument): Boolean {
    if (this !is DocumentTimelineTrackRef.TransitionTrackBar || !isUnmatchedObject) return false
    val slide = drawnSlide(doc, unmatchedSlideId) ?: return false
    return !MagicMoveUnmatchedTiming.playsOwnMotion(slide, nodeId)
}

/**
 * Whether the length of this Magic Move bar is set on its element, so it does not follow the duration of
 * the transition or of its phase. A spring of the element's own counts, because it settles in its own
 * time. A bar that a container carries has the length of that container. On a transition that cuts
 * unmatched objects, a length of their own never plays.
 */
internal fun DocumentTimelineTrackRef.TransitionTrackBar.hasOwnLength(doc: DeckDocument, themeName: String?): Boolean {
    val spec = MagicMoveElementEdits.effectiveTransition(doc, themeName, fromSlideId)
    val (durationMs, curve) = if (isUnmatchedObject) {
        if (spec?.fadeUnmatched == false) return false
        val motion = unmatchedRoot(doc)?.magicMove?.let { if (isUnmatchedExit) it.exit else it.enter }
        motion?.durationMs to motion?.curve
    } else {
        val morph = if (isTextMorph) spec?.text?.get(nodeId) ?: pairedTextMorph(doc, this) else null
        if (morph?.phases?.move?.durationMs != null) return true
        val element = spec?.elements?.get(nodeId)
        element?.durationMs to element?.curve
    }
    // A bar on a shared spring ignores a duration.
    return curve is Curve.Spring || (durationMs != null && trackPlan.curve !is Curve.Spring)
}

/** The top-level element that is this unmatched object or contains it. */
private fun DocumentTimelineTrackRef.TransitionTrackBar.unmatchedRoot(doc: DeckDocument): NodeSpec? {
    fun holds(node: NodeSpec): Boolean = node.id == nodeId || node.children.any(::holds)
    return drawnSlide(doc, unmatchedSlideId)?.nodes?.firstOrNull(::holds)
}

private val DocumentTimelineTrackRef.TransitionTrackBar.isUnmatchedObject: Boolean
    get() = (trackPlan.kind == TrackKind.TransitionExit || trackPlan.kind == TrackKind.TransitionEnter) && !nodeId.startsWith("@")

/** The bars of the element [nodeId] on the transition between the two slides. */
internal fun DocumentTimelineSnapshot.transitionBars(
    fromSlideId: String,
    toSlideId: String,
    nodeId: String,
): List<DocumentTimelineTrackRef.TransitionTrackBar> = trackRefsByTrackId.values.mapNotNull { ref ->
    (ref as? DocumentTimelineTrackRef.TransitionTrackBar)?.takeIf {
        it.fromSlideId == fromSlideId && it.toSlideId == toSlideId && it.nodeId == nodeId
    }
}
