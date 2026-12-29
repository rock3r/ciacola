package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.MagicMoveElementSpec
import dev.sebastiano.ciacola.document.MotionPath
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TransitionSpec

/**
 * Whether the travelling element [nodeId] has its own Magic Move choreography on [spec]: a manual
 * delay (`stagger.manual`) or an entry in `elements`.
 */
internal fun hasOwnMoveTiming(spec: TransitionSpec?, nodeId: String): Boolean =
    spec != null && (spec.stagger?.manual?.containsKey(nodeId) == true || spec.elements[nodeId]?.isEmpty == false)

/**
 * Whether the text element of [ref] has its own morph phases in `transition.text`: other phases than
 * the morph it would play without that entry ([pairedTextMorph]). An entry replaces the element's
 * whole morph, so one without phases drops those of the element's own morph, and counts too.
 */
internal fun hasOwnMovePhases(doc: DeckDocument, spec: TransitionSpec?, ref: DocumentTimelineTrackRef.TransitionTrackBar): Boolean {
    val own = spec?.text?.get(ref.nodeId)?.takeIf { ref.isTextMorph } ?: return false
    return own.phases != pairedTextMorph(doc, ref)?.phases
}

/** The Magic Move element a selected move bar edits, or `null` for any other track. */
internal fun DocumentTimelineTrackRef.magicMoveElement(): DocumentTimelineTrackRef.TransitionTrackBar? =
    (this as? DocumentTimelineTrackRef.TransitionTrackBar)?.takeIf {
        it.trackPlan.kind == TrackKind.TransitionMove && !it.nodeId.startsWith("@")
    }

/**
 * Writes one travelling element's own Magic Move timing and path into `transition.elements`, so
 * editing one element's bar never changes the others. Each call is one undoable mutation, or one
 * step of the active gesture.
 */
internal object MagicMoveElementEdits {

    fun element(doc: DeckDocument, themeName: String?, ref: DocumentTimelineTrackRef.TransitionTrackBar): MagicMoveElementSpec? =
        effectiveTransition(doc, themeName, ref.fromSlideId)?.elements?.get(ref.nodeId)

    fun effectiveTransition(doc: DeckDocument, themeName: String?, fromSlideId: String): TransitionSpec? =
        doc.slides.firstOrNull { it.id == fromSlideId }?.transition
            ?: DocumentTimelineMutationSupport.resolveActiveTheme(doc, themeName)?.motion?.transition

    fun setDuration(c: DocumentTimelineController, ref: DocumentTimelineTrackRef.TransitionTrackBar, durationMs: Int, useActiveGesture: Boolean) =
        update(c, ref, "Change move duration", useActiveGesture) { it.copy(durationMs = durationMs.coerceAtLeast(0)) }

    fun setCurve(c: DocumentTimelineController, ref: DocumentTimelineTrackRef.TransitionTrackBar, curve: Curve?, useActiveGesture: Boolean) =
        update(c, ref, "Change move easing", useActiveGesture) {
            // A spring settles in its own time, so it never keeps a duration of its own.
            if (curve is Curve.Spring) it.copy(curve = curve, durationMs = null) else it.copy(curve = curve)
        }

    fun setPath(c: DocumentTimelineController, ref: DocumentTimelineTrackRef.TransitionTrackBar, path: String?, useActiveGesture: Boolean) =
        update(c, ref, "Change move path", useActiveGesture) { it.copy(path = path) }

    /**
     * Removes the element's own delay, duration, easing, path and morph phases, so it moves with the
     * transition again. How its text splits and the delays of its pieces stay.
     */
    fun resetToTransition(c: DocumentTimelineController, ref: DocumentTimelineTrackRef.TransitionTrackBar): Boolean =
        c.applyDocumentMutation("Reset move to transition", useActiveGesture = false) { d ->
            DocumentTimelineMutationSupport.updateSlideTransition(d, c.activeThemeName, ref.fromSlideId) { tr ->
                val stagger = tr.stagger
                tr.copy(
                    elements = tr.elements - ref.nodeId,
                    text = if (hasOwnMovePhases(d, tr, ref)) withoutOwnPhases(d, tr.text, ref) else tr.text,
                    stagger = if (stagger != null && ref.nodeId in stagger.manual) stagger.copy(manual = stagger.manual - ref.nodeId) else stagger,
                )
            }
        }

    /** [text] with the phases of [ref]'s element as they are without its entry, which goes when it then changes nothing. */
    private fun withoutOwnPhases(
        doc: DeckDocument,
        text: Map<String, TextMorphSpec>,
        ref: DocumentTimelineTrackRef.TransitionTrackBar,
    ): Map<String, TextMorphSpec> {
        val entry = text[ref.nodeId] ?: return text
        val inherited = pairedTextMorph(doc, ref) ?: TextMorphSpec()
        val next = entry.copy(phases = inherited.phases)
        return if (next == inherited) text - ref.nodeId else text + (ref.nodeId to next)
    }

    /**
     * Replaces the element's own path with [transform] of it, as the stage path editor does. An
     * element without a path passes the straight line from its start to its end ([chord]).
     */
    fun editPathDoc(
        doc: DeckDocument,
        themeName: String?,
        ref: MagicMovePathRef,
        chord: MotionPath.Point,
        transform: (MotionPath) -> MotionPath?,
    ): DeckDocument {
        val current = effectiveTransition(doc, themeName, ref.fromSlideId)?.elements?.get(ref.nodeId)?.path
        // Edits start from the path as it plays, as the stage editor shows it.
        val path = current?.takeIf { it.isNotBlank() }?.let(MotionPath::parse)?.let { normalizeMagicMovePath(it, chord) }
            ?: straightPath(chord)
        val edited = transform(path) ?: return doc
        return DocumentTimelineMutationSupport.updateSlideTransition(doc, themeName, ref.fromSlideId) { tr ->
            val next = (tr.elements[ref.nodeId] ?: MagicMoveElementSpec()).copy(path = edited.toSvg())
            tr.copy(elements = tr.elements + (ref.nodeId to next))
        }
    }

    /** [setDuration] as a document transform, for edits that change several bars at once. */
    fun setDurationDoc(doc: DeckDocument, themeName: String?, ref: DocumentTimelineTrackRef.TransitionTrackBar, durationMs: Int) =
        updateDoc(doc, themeName, ref) { it.copy(durationMs = durationMs.coerceAtLeast(0)) }

    private fun update(
        c: DocumentTimelineController,
        ref: DocumentTimelineTrackRef.TransitionTrackBar,
        label: String,
        useActiveGesture: Boolean,
        transform: (MagicMoveElementSpec) -> MagicMoveElementSpec,
    ): Boolean = c.applyDocumentMutation(label, useActiveGesture) { d -> updateDoc(d, c.activeThemeName, ref, transform) }

    private fun updateDoc(
        doc: DeckDocument,
        themeName: String?,
        ref: DocumentTimelineTrackRef.TransitionTrackBar,
        transform: (MagicMoveElementSpec) -> MagicMoveElementSpec,
    ): DeckDocument = DocumentTimelineMutationSupport.updateSlideTransition(doc, themeName, ref.fromSlideId) { tr ->
        val next = transform(tr.elements[ref.nodeId] ?: MagicMoveElementSpec())
        tr.copy(elements = if (next.isEmpty) tr.elements - ref.nodeId else tr.elements + (ref.nodeId to next))
    }
}
