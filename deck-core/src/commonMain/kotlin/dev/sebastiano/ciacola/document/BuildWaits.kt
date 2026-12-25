package dev.sebastiano.ciacola.document

/**
 * What the builds of the slide [slideId] wait for, as [SegmentPlanner] reads it: a build starts after the one
 * that its `after` names, and after the build before it in its own element.
 *
 * It finds a new `after` for a build that waited for one that goes, so that it does not jump to the start
 * of its step.
 */
internal class BuildWaits(private val document: DeckDocument, private val slideId: String) {

    /** The waits on [slide] alone. Without the deck's theme, [lastEnding] and [waitsLike] can not compare every length. */
    constructor(slide: SlideSpec) : this(DeckDocument(id = slide.id, slides = listOf(slide)), slide.id)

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

    /** The build before [place] in its own element that plays on the same step: [place] starts after it. */
    private fun previousInElement(place: Place): Place? {
        val beat = buildAt(place).beat
        val index = nodes.getValue(place.nodeId).builds.subList(0, place.index).indexOfLast { it.playsOn(beat) }
        return if (index >= 0) Place(place.nodeId, index) else null
    }

    /**
     * What the build at [place] waits for on its step: the build that its `after` names, and the one before it
     * in its own element. When one of the two waits for the other, only the later one counts, so there are two
     * only when neither leads to the other. Empty for a build that starts with its step.
     */
    fun waits(place: Place): List<Wait> {
        val build = buildAt(place)
        if (!build.playsOn(build.beat)) return emptyList()
        val named = target(place)?.let { Wait(it, build.after) }
        val previous = previousInElement(place)?.takeIf { it != named?.place }?.let { Wait(it, null) }
        return when {
            named == null || previous == null -> listOfNotNull(named ?: previous)
            waitsFor(named.place, previous.place) -> listOf(named)
            waitsFor(previous.place, named.place) -> listOf(previous)
            else -> listOf(named, previous)
        }
    }

    /**
     * Whether the build at [place] waits for the same as the one at [other]: both for nothing, or [place] only
     * for what [other] waits for too. An `after` names one build, so when [other] waits for two, the one that
     * ends last is enough: that one decides when [other] starts.
     */
    fun waitsLike(place: Place, other: Place): Boolean {
        val own = waits(place).map { it.place }
        val others = waits(other).map { it.place }
        if (own.isEmpty() || others.isEmpty()) return own.isEmpty() && others.isEmpty()
        return others.containsAll(own) && (own.size == others.size || own.maxOf(::endMs) == others.maxOf(::endMs))
    }

    /** The one of [waits] that ends last, or `null` when there is none. */
    fun lastEnding(waits: List<Wait>): Wait? = if (waits.size <= 1) waits.firstOrNull() else waits.maxByOrNull { endMs(it.place) }

    /** Whether the waits of the build at [place] lead to the one at [other]. */
    private fun waitsFor(place: Place, other: Place): Boolean {
        val waiting = ArrayDeque(listOf(place))
        val seen = HashSet<Place>()
        while (waiting.isNotEmpty()) {
            val next = waiting.removeLast()
            for (waited in listOfNotNull(target(next), previousInElement(next))) {
                if (waited == other) return true
                if (seen.add(waited)) waiting += waited
            }
        }
        return false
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
            previousInElement(place)?.let { visit(it, null) }
        }
        visit(gone, null)
        return lastEnding(staying)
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
