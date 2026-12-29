package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.KeyboardTyping
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.document.TransitionSpec

/**
 * Which durations still time something after the author picks a spring. A spring settles in its own
 * time, the deck check reports a duration next to it, and Studio turns the Duration field off. So a
 * new spring clears the duration, except where one of these still reads it.
 */
internal object SpringDurations {

    /** Whether [build] of [node] fits the typing of a whole text into its duration, whatever its curve is. */
    fun typesWholeText(node: NodeSpec, build: Build): Boolean {
        val effect = DocumentTimelineAxisEdits.effectOf(build) ?: return false
        return KeyboardTyping.typesWholeText(effect, BuildEffectEdits.byOf(build), node)
    }

    /**
     * Whether an animation without its own duration still takes the one of [phase] on a Build Step when
     * that phase gets a spring: typing, or an animation that keeps its own curve
     * (see [DocumentTimelineMutationSupport.updateOwnTimingOfPhase]).
     */
    fun stepPhaseIsRead(doc: DeckDocument, snapshot: DocumentTimelineSnapshot, slideId: String, beatIndex: Int, phase: SlotPhase): Boolean {
        val kinds = DocumentTimelineMutationSupport.trackKindsOf(phase)
        return snapshot.trackRefsByTrackId.values.any { ref ->
            if (ref !is DocumentTimelineTrackRef.SlideBuildTrack) return@any false
            if (ref.slideId != slideId || ref.beatIndex != beatIndex || ref.trackPlan.kind !in kinds) return@any false
            val node = DocumentTimelineMutationSupport.findNodeOnSlide(doc, slideId, ref.nodeId) ?: return@any false
            val build = node.builds.getOrNull(ref.buildIndex) ?: return@any false
            val keepsItsCurve = ref.isTextMorph || build.beat != beatIndex
            build.durationMs == null && (typesWholeText(node, build) || (keepsItsCurve && build.curve.isTimed))
        }
    }

    /** Whether an element with its own curve and no duration still takes the one of [phase] of the Magic Move [tr]. */
    fun transitionPhaseIsRead(
        doc: DeckDocument,
        snapshot: DocumentTimelineSnapshot,
        tr: TransitionSpec,
        fromSlideId: String,
        phase: SlotPhase,
    ): Boolean = snapshot.trackRefsByTrackId.values.any { ref ->
        if (ref !is DocumentTimelineTrackRef.TransitionTrackBar || ref.fromSlideId != fromSlideId) return@any false
        if (DocumentTimelineMutationSupport.phaseForTransitionKind(ref.trackPlan.kind) != phase) return@any false
        if (phase == SlotPhase.Move) {
            // Only the words of a text read it: any other element takes the time that the spring needs.
            val own = tr.elements[ref.nodeId]
            ref.isTextMorph && own != null && own.durationMs == null && own.curve.isTimed
        } else {
            val own = MagicMoveUnmatchedEdits.motion(doc, ref)
            own != null && own.durationMs == null && own.curve.isTimed
        }
    }

    /** Whether this curve is set and plays for a duration. */
    private val Curve?.isTimed: Boolean get() = this != null && this !is Curve.Spring
}
