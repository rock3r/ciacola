package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.TrackPlan

/**
 * The builds of one step, replanned for a group Move without running the full planner.
 *
 * The planner starts a chained build at the latest end of its dependencies plus its own delay: the
 * previous build of the same node in the step, and the build its `after` names. When a group Move
 * shifts some builds (the seeds) by a delta, a chained build can shift by the full delta, by part
 * of it (its other dependency now ends later), or not at all. [dependencyEndShiftMs] gives that
 * shift for one build's dependency end, so the group edit can set the build's delay against where
 * its lead really ends.
 *
 * A seed keeps the start the group gives it, but never starts before its dependencies end. Every
 * build's shift lies between 0 and the delta, so the shifts grow with the delta.
 */
internal class TimelineStepReplan private constructor(
    private val tracks: List<TrackPlan>,
    private val dependencies: List<List<Int>>,
    private val seeds: BooleanArray,
) {

    /**
     * How far the dependency end of the build at [nodeId]/[buildIndex] moves when every seed moves
     * by [deltaMs]. It is 0 for a build this step does not chain.
     */
    fun dependencyEndShiftMs(nodeId: String, buildIndex: Int?, deltaMs: Int): Int {
        val index = tracks.indexOfFirst { it.nodeId == nodeId && it.buildIndex == buildIndex }
        if (index < 0 || !tracks[index].isSequenced || dependencies[index].isEmpty()) return 0
        val ends = arrayOfNulls<Int>(tracks.size)
        fun end(i: Int): Int = ends[i] ?: run {
            val track = tracks[i]
            val dependencyEnd = if (track.isSequenced && dependencies[i].isNotEmpty()) dependencies[i].maxOf { end(it) } else null
            val start = when {
                seeds[i] -> maxOf(track.startMs + deltaMs, dependencyEnd ?: Int.MIN_VALUE)
                dependencyEnd != null -> dependencyEnd + (track.startMs - track.dependencyEndMs)
                else -> track.startMs
            }
            (start + track.endMs - track.startMs).also { ends[i] = it }
        }
        return dependencies[index].maxOf { end(it) } - tracks[index].dependencyEndMs
    }

    companion object {
        /** The replan of [tracks] (one step of slide [slideId]) where the builds in [seeds] move. */
        fun of(doc: DeckDocument, slideId: String, tracks: List<TrackPlan>, seeds: Set<Pair<String, Int?>>): TimelineStepReplan {
            val edges = tracks.map { track -> dependenciesOf(doc, slideId, track, tracks).map { d -> d?.let { tracks.indexOfFirst { it === d } } ?: -1 } }
            val inCycle = leftByCycle(edges)
            return TimelineStepReplan(
                tracks = tracks,
                // As the planner does, a build caught in an `after` cycle keeps only its previous build.
                dependencies = edges.mapIndexed { i, (previous, after) ->
                    listOfNotNull(previous.takeIf { it >= 0 }, after.takeIf { it >= 0 && !inCycle[i] }).distinct()
                },
                seeds = BooleanArray(tracks.size) { (tracks[it].nodeId to tracks[it].buildIndex) in seeds },
            )
        }

        /**
         * The builds that a topological pass over [edges] (each build's previous and `after` index, or -1)
         * cannot order: those in or after an `after` cycle. The planner drops their `after`, and so does the replan.
         */
        private fun leftByCycle(edges: List<List<Int>>): BooleanArray {
            val inDegree = IntArray(edges.size)
            val dependents = Array(edges.size) { mutableListOf<Int>() }
            edges.forEachIndexed { i, deps ->
                deps.filter { it >= 0 }.distinct().forEach { d -> inDegree[i]++; dependents[d] += i }
            }
            val left = BooleanArray(edges.size) { true }
            val ready = ArrayDeque((edges.indices).filter { inDegree[it] == 0 })
            while (ready.isNotEmpty()) {
                val next = ready.removeFirst()
                left[next] = false
                dependents[next].forEach { if (--inDegree[it] == 0) ready += it }
            }
            return left
        }

        /**
         * The builds [track] is scheduled after, resolved as the planner does: the previous build of
         * the same node in this step, and the build its `after` names (a node's last build in this
         * step, or `node#buildId`), in that order. An `after` that points at itself or a later build
         * of its node is ignored.
         */
        private fun dependenciesOf(doc: DeckDocument, slideId: String, track: TrackPlan, tracks: List<TrackPlan>): List<TrackPlan?> {
            val index = track.buildIndex ?: return listOf(null, null)
            val previous = tracks.filter { it.nodeId == track.nodeId && (it.buildIndex ?: -1) in 0 until index }
                .maxByOrNull { it.buildIndex ?: -1 }
            val after = DocumentTimelineMutationSupport.findNodeOnSlide(doc, slideId, track.nodeId)
                ?.builds?.getOrNull(index)?.after?.let { raw ->
                    val targetNodeId = raw.substringBefore('#')
                    val targetBuildId = raw.substringAfter('#', missingDelimiterValue = "").ifEmpty { null }
                    val candidates = tracks.filter { it.nodeId == targetNodeId }
                    val target = if (targetBuildId == null) {
                        candidates.maxByOrNull { it.buildIndex ?: -1 }
                    } else {
                        val builds = DocumentTimelineMutationSupport.findNodeOnSlide(doc, slideId, targetNodeId)?.builds.orEmpty()
                        candidates.firstOrNull { c -> c.buildIndex?.let { builds.getOrNull(it)?.id } == targetBuildId }
                    }
                    target?.takeUnless { it.nodeId == track.nodeId && (it.buildIndex ?: -1) >= index }
                }
            return listOf(previous, after)
        }
    }
}
