package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.CurveEvaluator
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.MagicMoveNodeMotion
import dev.sebastiano.ciacola.document.MagicMoveUnmatchedTiming
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ReturnSlideEdits
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.UnmatchedMotion

/**
 * The unmatched Magic Move element a selected exit or enter bar edits, or `null` for any other track.
 * A bar for an object nested in an unmatched container is not one: playback carries it with its
 * container, so it cannot have motion of its own ([MagicMoveUnmatchedTiming.playsOwnMotion]).
 */
internal fun DocumentTimelineTrackRef.magicMoveUnmatchedElement(doc: DeckDocument): DocumentTimelineTrackRef.TransitionTrackBar? =
    (this as? DocumentTimelineTrackRef.TransitionTrackBar)?.takeIf {
        it.playsOwnUnmatchedMotion(drawnSlide(doc, it.unmatchedSlideId))
    }

/** Whether [this] is the exit or enter bar of an unmatched element that plays its own motion on [slide], the slide it lives on. */
internal fun DocumentTimelineTrackRef.TransitionTrackBar.playsOwnUnmatchedMotion(slide: SlideSpec?): Boolean =
    (trackPlan.kind == TrackKind.TransitionExit || trackPlan.kind == TrackKind.TransitionEnter) &&
        !nodeId.startsWith("@") &&
        slide != null && MagicMoveUnmatchedTiming.playsOwnMotion(slide, nodeId)

/** Whether [this] bar is an unmatched object leaving (on the source slide) rather than arriving. */
internal val DocumentTimelineTrackRef.TransitionTrackBar.isUnmatchedExit: Boolean
    get() = trackPlan.kind == TrackKind.TransitionExit

/** The slide the unmatched element of [this] bar lives on: the source slide for an exit, else the destination. */
internal val DocumentTimelineTrackRef.TransitionTrackBar.unmatchedSlideId: String
    get() = if (isUnmatchedExit) fromSlideId else toSlideId

/**
 * Writes one unmatched element's own Magic Move motion into its node's `magicMove.exit` or
 * `magicMove.enter`, so editing one element never changes the others. An unset field keeps the
 * transition's value; clearing the last field removes the side, and the `magicMove` object with it.
 * Each call is one undoable mutation, or one step of the active gesture.
 */
internal object MagicMoveUnmatchedEdits {

    fun node(doc: DeckDocument, ref: DocumentTimelineTrackRef.TransitionTrackBar): NodeSpec? =
        drawnSlide(doc, ref.unmatchedSlideId)?.let { DocumentTimelineMutationSupport.findNodeIn(it, ref.nodeId) }

    /** The element's own motion on this bar's side, or `null` when it follows the transition. */
    fun motion(doc: DeckDocument, ref: DocumentTimelineTrackRef.TransitionTrackBar): UnmatchedMotion? =
        node(doc, ref)?.magicMove?.let { if (ref.isUnmatchedExit) it.exit else it.enter }

    /**
     * The transition's phase for this bar's side, as the planner resolves it before any node's own
     * timing: `transition.delayMs + phase.delayMs`, the phase curve and duration.
     */
    fun phase(doc: DeckDocument, themeName: String?, ref: DocumentTimelineTrackRef.TransitionTrackBar): MagicMoveUnmatchedTiming.Phase? {
        val tr = MagicMoveElementEdits.effectiveTransition(doc, themeName, ref.fromSlideId) ?: return null
        val themeMotion = DocumentTimelineMutationSupport.resolveActiveTheme(doc, themeName)?.motion
        val timing = if (ref.isUnmatchedExit) tr.phases?.exit else tr.phases?.enter
        val defaultDuration = tr.durationMs ?: themeMotion?.durationMs ?: DEFAULT_TRANSITION_DURATION_MS
        val curve = timing?.curve ?: tr.curve ?: themeMotion?.curve ?: Curve.EaseInOut
        val duration = when (curve) {
            is Curve.Spring -> CurveEvaluator.springSettleDurationMs(curve.damping, curve.stiffness)
            else -> (timing?.durationMs ?: defaultDuration).coerceAtLeast(0)
        }
        val trDelay = tr.delayMs ?: 0
        return MagicMoveUnmatchedTiming.Phase(trDelay, timing, trDelay + (timing?.delayMs ?: 0), curve, duration, defaultDuration)
    }

    /** The element's delay before its stagger offset: its own, else the phase's (both after `transition.delayMs`). */
    fun ownBaseDelayMs(doc: DeckDocument, themeName: String?, ref: DocumentTimelineTrackRef.TransitionTrackBar): Int {
        val phase = phase(doc, themeName, ref) ?: return 0
        return MagicMoveUnmatchedTiming.resolve(motion(doc, ref), phase).baseDelayMs
    }

    /** The transition's own effect for this bar's side (`null` fades). */
    fun transitionEffect(tr: TransitionSpec?, ref: DocumentTimelineTrackRef.TransitionTrackBar): String? =
        if (ref.isUnmatchedExit) tr?.unmatchedExit else tr?.unmatchedEnter

    /** Sets the element's own effect. Its own direction goes when the effect that then plays has others. */
    fun setEffect(c: DocumentTimelineController, ref: DocumentTimelineTrackRef.TransitionTrackBar, effect: String?): Boolean {
        val inherited = transitionEffect(MagicMoveElementEdits.effectiveTransition(c.store.document, c.activeThemeName, ref.fromSlideId), ref)
        val playing = effect ?: inherited
        val directions = playing?.let(BuildEffectRegistry.Standard::find)?.supportedDirections.orEmpty()
        return update(c, ref, "Change unmatched effect", false) { own ->
            own.copy(
                effect = effect,
                direction = own.direction?.takeIf { directions.isEmpty() || it in directions },
                // Args belong to one effect: `distance` is in pixels for `fadeMove` and in ems for `rise`.
                args = if (playing == (own.effect ?: inherited)) own.args else emptyMap(),
            )
        }
    }

    fun setDirection(c: DocumentTimelineController, ref: DocumentTimelineTrackRef.TransitionTrackBar, direction: String?) =
        update(c, ref, "Change unmatched direction", false) { it.copy(direction = direction) }

    fun setDelay(c: DocumentTimelineController, ref: DocumentTimelineTrackRef.TransitionTrackBar, delayMs: Int?, useActiveGesture: Boolean) =
        update(c, ref, "Change unmatched delay", useActiveGesture) { it.copy(delayMs = delayMs?.coerceAtLeast(0)) }

    fun setDuration(c: DocumentTimelineController, ref: DocumentTimelineTrackRef.TransitionTrackBar, durationMs: Int?, useActiveGesture: Boolean) =
        update(c, ref, "Change unmatched duration", useActiveGesture) { it.copy(durationMs = durationMs?.coerceAtLeast(0)) }

    fun setCurve(c: DocumentTimelineController, ref: DocumentTimelineTrackRef.TransitionTrackBar, curve: Curve?, useActiveGesture: Boolean) =
        update(c, ref, "Change unmatched easing", useActiveGesture) {
            // A spring settles in its own time, so it never keeps a duration of its own.
            if (curve is Curve.Spring) it.copy(curve = curve, durationMs = null) else it.copy(curve = curve)
        }

    /** Removes the element's own effect, direction, timing and stagger offset, so it follows the transition again. */
    fun resetToTransition(c: DocumentTimelineController, ref: DocumentTimelineTrackRef.TransitionTrackBar): Boolean =
        c.applyDocumentMutation("Reset unmatched motion to transition", useActiveGesture = false) { d ->
            val withoutMotion = updateMagicMove(d, ref) { it.withSide(ref.isUnmatchedExit, null) }
            // Any write gives the slide its own copy of the theme's transition, so write only to remove an offset.
            if (!hasStaggerOffset(d, c.activeThemeName, ref)) return@applyDocumentMutation withoutMotion
            DocumentTimelineMutationSupport.updateSlideTransition(withoutMotion, c.activeThemeName, ref.fromSlideId) { tr ->
                tr.copy(stagger = tr.stagger?.let { it.copy(manual = it.manual - ref.nodeId) })
            }
        }

    /** Whether the element has anything of its own on this side: motion fields or a stagger offset. */
    fun hasOwnMotion(doc: DeckDocument, themeName: String?, ref: DocumentTimelineTrackRef.TransitionTrackBar): Boolean =
        motion(doc, ref)?.isEmpty == false || hasStaggerOffset(doc, themeName, ref)

    /** Whether the transition that plays, the slide's own or the theme's, has a stagger offset for the element. */
    private fun hasStaggerOffset(doc: DeckDocument, themeName: String?, ref: DocumentTimelineTrackRef.TransitionTrackBar): Boolean =
        MagicMoveElementEdits.effectiveTransition(doc, themeName, ref.fromSlideId)?.stagger?.manual?.containsKey(ref.nodeId) == true

    /** [setDuration] as a document transform, for edits that change several bars at once. */
    fun setDurationDoc(doc: DeckDocument, ref: DocumentTimelineTrackRef.TransitionTrackBar, durationMs: Int?) =
        updateDoc(doc, ref) { it.copy(durationMs = durationMs?.coerceAtLeast(0)) }

    private fun update(
        c: DocumentTimelineController,
        ref: DocumentTimelineTrackRef.TransitionTrackBar,
        label: String,
        useActiveGesture: Boolean,
        transform: (UnmatchedMotion) -> UnmatchedMotion,
    ): Boolean = c.applyDocumentMutation(label, useActiveGesture) { d -> updateDoc(d, ref, transform) }

    private fun updateDoc(
        doc: DeckDocument,
        ref: DocumentTimelineTrackRef.TransitionTrackBar,
        transform: (UnmatchedMotion) -> UnmatchedMotion,
    ): DeckDocument = updateMagicMove(doc, ref) { magicMove ->
        val current = magicMove?.let { if (ref.isUnmatchedExit) it.exit else it.enter } ?: UnmatchedMotion()
        magicMove.withSide(ref.isUnmatchedExit, transform(current).takeUnless { it.isEmpty })
    }

    /** Changes the element's `magicMove`. A return slide keeps the change itself: the element belongs to its hub. */
    private fun updateMagicMove(
        doc: DeckDocument,
        ref: DocumentTimelineTrackRef.TransitionTrackBar,
        transform: (MagicMoveNodeMotion?) -> MagicMoveNodeMotion?,
    ): DeckDocument = if (doc.slides.any { it.id == ref.unmatchedSlideId && it.reprise != null }) {
        ReturnSlideEdits.setMagicMove(doc, ref.unmatchedSlideId, ref.nodeId, transform(node(doc, ref)?.magicMove))
    } else {
        DocumentTimelineMutationSupport.updateNodeOnSlide(doc, ref.unmatchedSlideId, ref.nodeId) { it.copy(magicMove = transform(it.magicMove)) }
    }

    private fun MagicMoveNodeMotion?.withSide(exit: Boolean, motion: UnmatchedMotion?): MagicMoveNodeMotion? {
        val base = this ?: MagicMoveNodeMotion()
        val next = if (exit) base.copy(exit = motion) else base.copy(enter = motion)
        return next.takeUnless { it.enter == null && it.exit == null }
    }

    /** The planner's fallback when neither the transition nor the theme sets a duration. */
    private const val DEFAULT_TRANSITION_DURATION_MS = 500
}
