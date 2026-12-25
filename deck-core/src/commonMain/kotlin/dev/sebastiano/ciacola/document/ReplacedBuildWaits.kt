package dev.sebastiano.ciacola.document

/** Keeps what waits for what when an edit replaces animations of an element by new ones. */
object ReplacedBuildWaits {

    /**
     * [after], which is [before] with builds of the element [nodeId] deleted ([DeckStructureEdits.deleteBuild])
     * and new ones put in their places. [isReplaced] tells which builds in [before] are gone, by index, and
     * [isNew] which ones in [after] are new. The builds that stay keep their order.
     *
     * On each step where a new build plays:
     * - A build of another element that waited for a replaced one waits for the new one in its place. The last
     *   new build on the step takes the place of the last replaced one, and of each one without a new build.
     * - When the replaced builds opened the element's sequence and waited for another element, the first new
     *   build takes over that `after`. One with a hand-set start ([hasOwnStart]) does not: the planner ignores
     *   such a start on a build that waits, and that would silently drop what the author copied.
     *
     * On other steps [after] stays as it is: there the waits lead past the deleted builds.
     *
     * New links follow the order that [before] has, so they make no loop on their own step. A chart or table
     * that plays over several steps (`perBeat`) takes its `after` to the later ones, where the order can be
     * another. A new link that closes a loop there is left out.
     */
    fun keep(
        before: DeckDocument,
        after: DeckDocument,
        slideId: String,
        nodeId: String,
        isReplaced: (Int) -> Boolean,
        isNew: (Int) -> Boolean,
        hasOwnStart: (Int) -> Boolean,
    ): DeckDocument {
        val oldNodes = nodesOf(before, slideId)
        val old = oldNodes[nodeId]?.builds ?: return after
        val new = nodesOf(after, slideId)[nodeId]?.builds ?: return after
        val waits = BuildWaits(before, slideId)
        val newOn = new.indices.filter { isNew(it) && new[it].playsOn(new[it].beat) }.groupBy { new[it].beat }
        val afters = HashMap<BuildWaits.Place, String?>()
        val newIds = HashMap<Int, String>()
        val usedIds = new.mapNotNullTo(HashSet()) { it.id }

        /**
         * The name of the element means its last build on the step, so another one needs an id. With [exact] it
         * always gets one: on a later step, the name alone would mean another build.
         */
        fun refTo(index: Int, exact: Boolean): String {
            if (!exact && new.indexOfLast { it.playsOn(new[index].beat) } == index) return nodeId
            val id = new[index].id ?: newIds.getOrPut(index) { generateSequence(1) { it + 1 }.map { "b$it" }.first { usedIds.add(it) } }
            return "$nodeId#$id"
        }

        for ((id, node) in oldNodes) {
            if (id == nodeId) continue
            node.builds.forEachIndexed { index, build ->
                val place = BuildWaits.Place(id, index)
                val waited = waits.target(place)?.takeIf { it.nodeId == nodeId && isReplaced(it.index) } ?: return@forEachIndexed
                val landed = newOn[build.beat] ?: return@forEachIndexed
                val replaced = old.indices.filter { isReplaced(it) && old[it].playsOn(build.beat) }
                val slot = replaced.indexOf(waited.index)
                val exact = (build as? Build.Enter)?.perBeat == true && '#' in build.after.orEmpty()
                afters[place] = refTo(if (slot == replaced.lastIndex) landed.last() else landed.getOrElse(slot) { landed.last() }, exact)
            }
        }
        // A build that stays can have got the wait of the deleted one before it. A new one is in that place now.
        old.indices.filterNot(isReplaced).zip(new.indices.filterNot(isNew)).forEach { (oldIndex, newIndex) ->
            val changed = old[oldIndex].after != new[newIndex].after
            if (changed && new[newIndex].beat in newOn) afters[BuildWaits.Place(nodeId, newIndex)] = null
        }
        for ((beat, landed) in newOn) {
            val first = landed.first()
            val oldFirst = old.indexOfFirst { it.playsOn(beat) }
            if (oldFirst < 0 || !isReplaced(oldFirst) || new.indexOfFirst { it.playsOn(beat) } != first || hasOwnStart(first)) continue
            if (waits.target(BuildWaits.Place(nodeId, oldFirst)) != null) afters[BuildWaits.Place(nodeId, first)] = old[oldFirst].after
        }

        fun rewire(node: NodeSpec): NodeSpec {
            val builds = node.builds.mapIndexed { index, build ->
                val place = BuildWaits.Place(node.id, index)
                val linked = if (place in afters) build.withAfter(afters[place]) else build
                newIds[index]?.takeIf { node.id == nodeId }?.let { linked.withId(it) } ?: linked
            }
            return node.copy(builds = builds).withChildren(node.children.map(::rewire))
        }
        fun linked() = DeckStructureEdits.updateSlide(after, slideId) { slide -> slide.copy(nodes = slide.nodes.map(::rewire)) }

        // What the new builds wait for goes first: the others then still wait for the new builds.
        for (place in afters.keys.sortedBy { it.nodeId != nodeId }) {
            if (afters[place] != null && waitsForItself(linked(), slideId, place) && !waitsForItself(after, slideId, place)) afters -= place
        }
        return if (afters.isEmpty()) after else linked()
    }

    /** Whether the build at [place] waits for itself, over other builds, on any step that it plays on. */
    private fun waitsForItself(document: DeckDocument, slideId: String, place: BuildWaits.Place): Boolean {
        val nodes = nodesOf(document, slideId)
        val lastBeat = document.slides.first { it.id == slideId }.beats.lastIndex
        return (0..lastBeat).any { beat ->
            fun planned(node: NodeSpec, index: Int) = SegmentPlanner.isPlannedOn(node, index, beat, lastBeat)
            fun waitedFor(from: BuildWaits.Place): List<BuildWaits.Place> {
                val node = nodes.getValue(from.nodeId)
                val previous = (0 until from.index).lastOrNull { planned(node, it) }?.let { BuildWaits.Place(node.id, it) }
                val named = node.builds[from.index].after?.let { ref ->
                    val target = nodes[ref.substringBefore('#')] ?: return@let null
                    val id = ref.substringAfter('#', "").takeIf { '#' in ref }
                    target.builds.indices.lastOrNull { (id == null || target.builds[it].id == id) && planned(target, it) }
                        ?.takeIf { target.id != from.nodeId || it < from.index }
                        ?.let { BuildWaits.Place(target.id, it) }
                }
                return listOfNotNull(previous, named)
            }
            if (!planned(nodes.getValue(place.nodeId), place.index)) return@any false
            val waiting = ArrayDeque(waitedFor(place))
            val seen = HashSet<BuildWaits.Place>()
            while (waiting.isNotEmpty()) {
                val next = waiting.removeLast()
                if (next == place) return@any true
                if (seen.add(next)) waiting += waitedFor(next)
            }
            false
        }
    }

    private fun nodesOf(document: DeckDocument, slideId: String): Map<String, NodeSpec> =
        SegmentStaggerOrdering.flattenSlideNodes(document.slides.firstOrNull { it.id == slideId }?.nodes.orEmpty()).associate { it.node.id to it.node }
}
