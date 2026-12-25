package dev.sebastiano.ciacola.document

/**
 * What the builds of the slide [slideId] wait for, as [SegmentPlanner] reads it: a build starts after the one
 * that its `after` names, and after the build before it in its own element.
 *
 * It finds a new `after` for a build that waited for one that goes, so that it does not jump to the start
 * of its step.
 */
internal class BuildWaits(private val document: DeckDocument, private val slideId: String) {

    /** Build [index] of the element [nodeId]. */
    data class Place(val nodeId: String, val index: Int)

    /** The build at [place], and the `after` that led to it: `null` when list order did. */
    data class Wait(val place: Place, val after: String?)

    private val nodes: Map<String, NodeSpec> =
        SegmentStaggerOrdering.flattenSlideNodes(document.slides.first { it.id == slideId }.nodes).associate { it.node.id to it.node }

    private val plans = HashMap<Int, SegmentPlan>()

    private fun buildAt(place: Place): Build = nodes.getValue(place.nodeId).builds[place.index]

    /** The build that the `after` of [place] names on its step, or `null` when it waits for none that way. */
    fun target(place: Place): Place? {
        val build = buildAt(place)
        val after = build.after ?: return null
        val nodeId = after.substringBefore('#')
        val builds = nodes[nodeId]?.builds ?: return null
        val index = if ('#' in after) {
            val id = after.substringAfter('#')
            builds.indexOfLast { it.id == id && it.playsOn(build.beat) }
        } else {
            builds.indexOfLast { it.playsOn(build.beat) }
        }
        // A build cannot wait for itself or for a later one of its element: the planner ignores that.
        if (index < 0 || (nodeId == place.nodeId && index >= place.index)) return null
        return Place(nodeId, index)
    }

    /**
     * What a build of [followerId] waits for once [gone] goes, and with it every build that [isRemoved]. It
     * follows the waits of the removed builds to the ones that stay, and takes the one that ends last. `null`
     * when none stays. A build of [followerId] itself is left out: list order takes care of it.
     */
    fun remaining(followerId: String, gone: Place, isRemoved: (Place) -> Boolean): Wait? {
        val staying = ArrayList<Wait>()
        val seen = HashSet<Place>()
        fun visit(place: Place, after: String?) {
            if (!seen.add(place)) return
            if (!isRemoved(place)) {
                if (place.nodeId != followerId) staying += Wait(place, after)
                return
            }
            val build = buildAt(place)
            target(place)?.let { visit(it, build.after) }
            val previous = nodes.getValue(place.nodeId).builds.subList(0, place.index).indexOfLast { it.playsOn(build.beat) }
            if (previous >= 0) visit(Place(place.nodeId, previous), null)
        }
        visit(gone, null)
        return if (staying.size <= 1) staying.firstOrNull() else staying.maxByOrNull { endMs(it.place) }
    }

    private fun endMs(place: Place): Int {
        val beat = buildAt(place).beat
        return plans.getOrPut(beat) { SegmentPlanner.planSegment(document, slideId, beat) }.tracks
            .firstOrNull { it.nodeId == place.nodeId && it.buildIndex == place.index }?.endMs ?: 0
    }
}

/**
 * Whether this build starts on step [beat] and has a start and an end there. Playback and simulation builds
 * have none, and on step 0 a change is part of the slide's resting state.
 */
internal fun Build.playsOn(beat: Int): Boolean =
    this.beat == beat && this !is Build.Playback && this !is Build.Sim && !(beat == 0 && this is Build.Change)
