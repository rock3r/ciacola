package dev.sebastiano.ciacola.document

/**
 * Keeps the timing of a slide when an edit adds a build to an element, or takes an emptied change from it.
 *
 * - The name of an element alone in `after` means its last build on the step. When the element gets a new
 *   last build there, each build of another element that waited for the old one now names it (`node#id`).
 * - A start that the author set by hand moves the first build of an element on a step. It goes when that
 *   build goes, or when another one now plays first.
 */
object EditedBuildLinks {

    /**
     * [after], which is [before] with builds added to the element [nodeId], or changes taken from it. Both
     * have the same build steps. [originalIndex] gives the index in [before] of a build in [after], or `null`
     * for a new one. Without it, the edit must be one that writes values, such as [JsonMergePatch.applyEditAtBeat]
     * or [JsonMergePatch.applyToAllBeats]: see [pairedBuilds].
     */
    fun follow(
        before: DeckDocument,
        after: DeckDocument,
        slideId: String,
        nodeId: String,
        originalIndex: ((Int) -> Int?)? = null,
    ): DeckDocument {
        if (after === before) return after
        val old = nodesOf(before, slideId)[nodeId] ?: return after
        val nodes = nodesOf(after, slideId)
        val new = nodes[nodeId] ?: return after
        if (old.builds == new.builds) return after
        val originals = if (originalIndex != null) new.builds.indices.map(originalIndex) else pairedBuilds(old.builds, new.builds) ?: return after
        if (originals == old.builds.indices.toList()) return after
        return withoutStaleStarts(withKeptWaits(after, slideId, nodes, old, new, originals), slideId, old, new, originals)
    }

    /** [follow] for each element of [slideId], for an edit that writes values to more than one. */
    internal fun followAll(before: DeckDocument, after: DeckDocument, slideId: String): DeckDocument {
        val old = nodesOf(before, slideId)
        val edited = nodesOf(after, slideId).values.filter { node -> old[node.id].let { it != null && it.builds != node.builds } }
        // Each element is compared on its own, so an id that one of them gets does not count as an edit of the next.
        return edited.fold(after) { acc, node -> follow(before, acc, slideId, node.id) }
    }

    /**
     * The index in [old] of each build in [new], or `null` for a new one, after an edit that writes values.
     * Such an edit adds a change only on a step without one. Of the changes on a step, it takes away only
     * those at the end. All other builds stay, in their order. `null` when the lists do not fit that.
     */
    private fun pairedBuilds(old: List<Build>, new: List<Build>): List<Int?>? {
        fun places(builds: List<Build>) = builds.indices.groupBy { i -> builds[i].let { if (it is Build.Change) it.beat else null } }
        val oldPlaces = places(old)
        val newPlaces = places(new)
        if (oldPlaces[null].orEmpty().size != newPlaces[null].orEmpty().size) return null
        val originals = arrayOfNulls<Int>(new.size)
        for ((key, indices) in newPlaces) indices.zip(oldPlaces[key].orEmpty()).forEach { (index, original) -> originals[index] = original }
        return originals.toList()
    }

    private fun withKeptWaits(
        after: DeckDocument,
        slideId: String,
        nodes: Map<String, NodeSpec>,
        old: NodeSpec,
        new: NodeSpec,
        originals: List<Int?>,
    ): DeckDocument {
        // In the element itself, the name alone always means that build or a later one, so the planner ignores it.
        val followers = nodes.values.filter { node -> node.id != new.id && node.builds.any { waitsByName(it, new.id) } }
        if (followers.isEmpty()) return after
        val lastBeat = after.slides.first { it.id == slideId }.beats.lastIndex
        val newIds = HashMap<Int, String>()
        val usedIds = new.builds.mapNotNullTo(HashSet()) { it.id }
        val refs = HashMap<Int, String>()
        for (beat in followers.flatMapTo(HashSet()) { node -> node.builds.filter { waitsByName(it, new.id) }.map(Build::beat) }) {
            val waited = lastPlannedOn(old, beat, lastBeat) ?: continue
            val last = lastPlannedOn(new, beat, lastBeat) ?: continue
            if (originals[last] != null) continue
            val target = originals.indexOf(waited)
            // A piece by piece enter that began on an earlier step can not be named here: an id must be on the same step.
            if (target < 0 || new.builds[target].beat != beat) continue
            val id = new.builds[target].id
                ?: newIds.getOrPut(target) { generateSequence(1) { it + 1 }.map { "b$it" }.first { usedIds.add(it) } }
            refs[beat] = "${new.id}#$id"
        }
        if (refs.isEmpty()) return after

        fun rewrite(node: NodeSpec): NodeSpec {
            val builds = node.builds.mapIndexed { index, build ->
                when {
                    node.id == new.id -> newIds[index]?.let(build::withId) ?: build
                    waitsByName(build, new.id) -> refs[build.beat]?.let(build::withAfter) ?: build
                    else -> build
                }
            }
            val linked = if (builds == node.builds) node else node.copy(builds = builds)
            return if (node.children.isEmpty()) linked else linked.withChildren(node.children.map(::rewrite))
        }
        return DeckStructureEdits.updateSlide(after, slideId) { slide -> slide.copy(nodes = slide.nodes.map(::rewrite)) }
    }

    /**
     * Whether [build] waits for the last build of [nodeId] on its step, and can name that build instead. A
     * `perBeat` build takes its `after` to later steps too, where an id would name nothing, so it keeps the name.
     */
    private fun waitsByName(build: Build, nodeId: String): Boolean =
        build.after == nodeId && build.playsOn(build.beat) && (build as? Build.Enter)?.perBeat != true

    private fun lastPlannedOn(node: NodeSpec, beat: Int, lastBeat: Int): Int? =
        node.builds.indices.lastOrNull { SegmentPlanner.isPlannedOn(node, it, beat, lastBeat) }

    private fun withoutStaleStarts(
        after: DeckDocument,
        slideId: String,
        old: NodeSpec,
        new: NodeSpec,
        originals: List<Int?>,
    ): DeckDocument {
        val beats = after.slides.first { it.id == slideId }.beats
        val stale = beats.indices.filterTo(HashSet()) { step ->
            if (new.id !in beats[step].stagger?.manual.orEmpty()) return@filterTo false
            // Without a build on the step before the edit, the start is not one that this edit can make stale.
            val moved = SegmentPlanner.firstPlannedBuildOn(old, step, beats.lastIndex) ?: return@filterTo false
            val first = SegmentPlanner.firstPlannedBuildOn(new, step, beats.lastIndex)
            // The tracks of a specimen can take part in a step without a build ([ManualStarts.replace]).
            if (first == null) new.specimen == null else originals[first] != moved
        }
        if (stale.isEmpty()) return after
        return DeckStructureEdits.updateSlide(after, slideId) { slide ->
            slide.copy(beats = slide.beats.mapIndexed { step, beat -> if (step in stale) beat.withoutManualDelays(setOf(new.id)) else beat })
        }
    }

    private fun nodesOf(document: DeckDocument, slideId: String): Map<String, NodeSpec> =
        SegmentStaggerOrdering.flattenSlideNodes(document.slides.firstOrNull { it.id == slideId }?.nodes.orEmpty()).associate { it.node.id to it.node }
}
