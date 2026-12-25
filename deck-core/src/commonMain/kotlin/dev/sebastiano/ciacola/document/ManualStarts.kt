package dev.sebastiano.ciacola.document

/**
 * A start that the author gave by hand, and the index of the build that it moves. The planner ignores it
 * ([counts] is `false`) on a step where that build waits for another one.
 */
data class ManualStart(val buildIndex: Int, val delayMs: Int, val counts: Boolean)

/**
 * The starts that the author gave an element by hand. A slide keeps them outside the element, one for
 * each build step (`beats[].stagger.manual`). Such a start moves the first build that plays on its step.
 */
object ManualStarts {
    /** The manual starts of [node] on [slideId], by build step. One on a step without a build is left out. */
    fun of(document: DeckDocument, slideId: String, node: NodeSpec): Map<Int, ManualStart> {
        val slide = document.slides.firstOrNull { it.id == slideId } ?: return emptyMap()
        val result = HashMap<Int, ManualStart>()
        slide.beats.forEachIndexed { step, beat ->
            val delayMs = beat.stagger?.manual?.get(node.id)
            val buildIndex = if (delayMs != null) SegmentPlanner.firstPlannedBuildOn(node, step, slide.beats.lastIndex) else null
            if (delayMs != null && buildIndex != null) {
                // A build that waits for another element does so only on the steps where that one plays too.
                val waits = SegmentPlanner.planSegment(document, slideId, step).tracks
                    .any { it.nodeId == node.id && it.buildIndex == buildIndex && it.isSequenced }
                result[step] = ManualStart(buildIndex, delayMs, counts = !waits)
            }
        }
        return result
    }

    /**
     * [document] with the manual starts of the element [nodeId] replaced. [delayOf] gives the delay for a
     * build step and the index of the build that a delay moves there, or `null` for none. A step without
     * a build keeps no delay, except on a specimen: its own tracks can take part in a step without one.
     */
    fun replace(document: DeckDocument, slideId: String, nodeId: String, delayOf: (step: Int, buildIndex: Int) -> Int?): DeckDocument =
        DeckStructureEdits.updateSlide(document, slideId) { slide ->
            val node = SegmentStaggerOrdering.flattenSlideNodes(slide.nodes).first { it.node.id == nodeId }.node
            slide.copy(
                beats = slide.beats.mapIndexed { step, beat ->
                    val buildIndex = SegmentPlanner.firstPlannedBuildOn(node, step, slide.beats.lastIndex)
                    if (buildIndex == null && node.specimen != null) return@mapIndexed beat
                    val delayMs = buildIndex?.let { delayOf(step, it) }
                    if (delayMs == null) beat.withoutManualDelays(setOf(nodeId)) else beat.withManualDelays(mapOf(nodeId to delayMs))
                },
            )
        }
}
