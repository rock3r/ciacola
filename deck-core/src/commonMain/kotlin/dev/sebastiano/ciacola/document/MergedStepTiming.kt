package dev.sebastiano.ciacola.document

/** The timing of the step that is left when [DeckStructureEdits.deleteBeat] merges a step into the one before. */
internal object MergedStepTiming {

    /**
     * The step before [beat] on [slide], with the `phases` and `stagger` of the merged step. A step has one
     * rule for all its animations:
     * - When only [beat] has animations on its timeline, the merged step takes over its rule.
     * - Otherwise the step before keeps its own. When [beat] has another stagger, each element of [movedIds]
     *   keeps its stagger offset as a manual delay. With the same stagger on both, the moved elements
     *   continue it, so a step that "On click" split goes back to how it was.
     *
     * [movedIds] are the elements that animate on [beat] and not on the step before. Their manual delays move
     * along in each case.
     */
    fun of(document: DeckDocument, slide: SlideSpec, beat: Int, movedIds: Set<String>): BeatSpec {
        val previous = slide.beats[beat - 1]
        val deleted = slide.beats[beat]
        val nodes = SegmentStaggerOrdering.flattenSlideNodes(slide.nodes).map { it.node }
        fun firstOn(node: NodeSpec, step: Int) = SegmentPlanner.firstPlannedBuildOn(node, step, slide.beats.lastIndex)
        // A change that moves to the first step does not play there: it becomes part of the slide's resting state.
        val joining = nodes.filter { node -> firstOn(node, beat)?.let { beat > 1 || node.builds[it] !is Build.Change } == true }.map { it.id }.toSet()
        if (joining.isNotEmpty() && nodes.none { firstOn(it, beat - 1) != null }) return previous.copy(phases = deleted.phases, stagger = deleted.stagger)
        val delays = deleted.stagger?.manual.orEmpty().filterKeys { it in movedIds }
        if (previous.stagger.rule() == deleted.stagger.rule()) return previous.withManualDelays(delays)
        // Without an entry, the stagger of the step before would move an element that has no offset.
        val previousMoves = previous.stagger.rule().let { it.ms != 0 || (it.totalMs ?: 0) != 0 }
        val offsets = staggerOffsets(document, slide, beat).filter { (id, ms) -> id in movedIds && id in joining && (ms != 0 || previousMoves) }
        return previous.withManualDelays(delays + offsets)
    }

    private fun Stagger?.rule(): Stagger = (this ?: Stagger()).copy(manual = emptyMap())

    /** How much later the stagger of [beat] starts each element that waits for nothing there: its plan with and without it. */
    private fun staggerOffsets(document: DeckDocument, slide: SlideSpec, beat: Int): Map<String, Int> {
        fun starts(doc: DeckDocument) = SegmentPlanner.planSegment(doc, slide.id, beat).tracks
            .filter { it.kind != TrackKind.SpecimenTrack && !it.isSequenced }
            .associate { it.nodeId to it.startMs }
        val plain = DeckStructureEdits.updateSlide(document, slide.id) { s ->
            s.copy(beats = s.beats.mapIndexed { index, spec -> if (index == beat) spec.copy(stagger = null) else spec })
        }
        val plainStarts = starts(plain)
        return starts(document).mapValues { (id, startMs) -> startMs - (plainStarts[id] ?: startMs) }
    }
}
