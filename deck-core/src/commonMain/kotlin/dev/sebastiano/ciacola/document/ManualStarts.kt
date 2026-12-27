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

    /**
     * [after], which is [before] with builds of the element [nodeId] deleted or in another order. A manual
     * start stays only where it still moves the same build. [originalIndex] gives the index in [before] of a
     * build in [after]. Both documents have the same build steps.
     */
    internal fun followBuilds(
        before: DeckDocument,
        after: DeckDocument,
        slideId: String,
        nodeId: String,
        originalIndex: (Int) -> Int,
    ): DeckDocument {
        val slide = before.slides.firstOrNull { it.id == slideId } ?: return after
        if (slide.beats.all { it.stagger?.manual.isNullOrEmpty() }) return after
        val node = SegmentStaggerOrdering.flattenSlideNodes(slide.nodes).firstOrNull { it.node.id == nodeId }?.node ?: return after
        val starts = of(before, slideId, node)
        val followed = replace(after, slideId, nodeId) { step, index ->
            starts[step]?.takeIf { it.buildIndex == originalIndex(index) }?.delayMs
        }
        return withoutRevived(before, followed, slideId)
    }

    /**
     * [after], which is [before] with other values for the elements [nodeIds]. Such an edit can change the
     * steps that a build plays on: a chart of another type can have fewer pieces to bring in over several
     * steps. A manual start stays only where it still moves the same build.
     */
    fun followValues(before: DeckDocument, after: DeckDocument, slideId: String, nodeIds: Collection<String>): DeckDocument {
        val slide = before.slides.firstOrNull { it.id == slideId } ?: return after
        if (slide.beats.all { it.stagger?.manual.isNullOrEmpty() }) return after
        fun nodesOf(document: DeckDocument): Map<String, NodeSpec> =
            SegmentStaggerOrdering.flattenSlideNodes(document.slides.first { it.id == slideId }.nodes).associate { it.node.id to it.node }
        val nodesBefore = nodesOf(before)
        val nodesAfter = nodesOf(after)
        val followed = nodeIds.fold(after) { document, id ->
            val old = nodesBefore[id] ?: return@fold document
            val new = nodesAfter[id]?.takeIf { it != old } ?: return@fold document
            val starts = of(before, slideId, old)
            replace(document, slideId, id) { step, index ->
                starts[step]?.takeIf { placeAmongAnimations(old, it.buildIndex) == placeAmongAnimations(new, index) }?.delayMs
            }
        }
        return withoutRevived(before, followed, slideId)
    }

    /** The place of a build among the ones that an edit of values never adds or removes, or `null` for a change. */
    private fun placeAmongAnimations(node: NodeSpec, buildIndex: Int): Int? =
        if (node.builds[buildIndex] is Build.Change) null else node.builds.take(buildIndex).count { it !is Build.Change }

    /**
     * [after], an edit of [before] with the same build steps, without each manual start that did not count
     * in [before] and would count now, because its build no longer waits for another one.
     */
    fun withoutRevived(before: DeckDocument, after: DeckDocument, slideId: String): DeckDocument {
        val ignoredBefore = ignored(before, slideId)
        if (ignoredBefore.isEmpty()) return after
        val ignoredAfter = ignored(after, slideId)
        val revived = ignoredBefore.mapValues { (step, ids) -> ids - ignoredAfter[step].orEmpty() }
        if (revived.values.all { it.isEmpty() }) return after
        return DeckStructureEdits.updateSlide(after, slideId) { slide ->
            slide.copy(beats = slide.beats.mapIndexed { step, beat -> beat.withoutManualDelays(revived[step].orEmpty()) })
        }
    }

    /** The elements on [slideId] whose manual start does not count, by build step. */
    private fun ignored(document: DeckDocument, slideId: String): Map<Int, Set<String>> {
        val slide = document.slides.firstOrNull { it.id == slideId } ?: return emptyMap()
        val result = HashMap<Int, Set<String>>()
        slide.beats.forEachIndexed { step, beat ->
            val ids = beat.stagger?.manual?.keys.orEmpty()
            if (ids.isEmpty()) return@forEachIndexed
            // The first track of an element is the build that its manual start would move.
            val waiting = SegmentPlanner.planSegment(document, slideId, step).tracks
                .filter { it.kind != TrackKind.SpecimenTrack && it.nodeId in ids }
                .distinctBy { it.nodeId }
                .filter { it.isSequenced }
                .mapTo(HashSet()) { it.nodeId }
            if (waiting.isNotEmpty()) result[step] = waiting
        }
        return result
    }
}
