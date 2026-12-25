package dev.sebastiano.ciacola.document

import kotlin.math.abs
import kotlin.math.round
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Keeps the end of a motion path on the end of its move when an edit moves the element.
 *
 * A `change` build stores where the move ends twice: its `path` ends there, relative to where the
 * build starts, and its `frame` ends there on the stage. Playback follows the path and then shows
 * the frame, so when the two differ the element jumps at the end of the build.
 */
object MotionPathEnds {

    /** A path stores two decimals, so an end this close to the frame's is the same place. */
    private const val SAME_END = 0.011

    /**
     * Returns [after], an edit of [before], with the end of each motion path moved to the end of its
     * build's move, when the edit changed how far that build moves the element. The last point takes
     * its own control with it, as when the author drags it, and a build that aligns to its path aims
     * its end rotation again, also when the edit only changed the rotation it starts with. Paths of
     * builds that the edit did not touch keep their text.
     */
    fun follow(before: NodeSpec, after: NodeSpec): NodeSpec {
        val oldPaths = pathBuildIndices(before)
        val newPaths = pathBuildIndices(after)
        if (oldPaths.size != newPaths.size) return after
        return followAll(before, after, oldPaths.zip(newPaths))
    }

    /**
     * As [follow] above, for an edit that deletes, reorders or copies builds. [originalIndex] gives the
     * index in [before] of the build at an index in [after]: for a copy, of the build it was made from.
     */
    fun follow(before: NodeSpec, after: NodeSpec, originalIndex: (Int) -> Int): NodeSpec =
        followAll(before, after, pathBuildIndices(after).map { originalIndex(it) to it })

    /** Moves the end of each path in [pairs]: the index of its build in [before], then in [after]. */
    private fun followAll(before: NodeSpec, after: NodeSpec, pairs: List<Pair<Int, Int>>): NodeSpec =
        try {
            // In playback order: a new end rotation of one build is where the next one starts.
            pairs.fold(after) { node, (oldIndex, newIndex) -> followOne(before, oldIndex, node, newIndex) }
        } catch (_: IllegalArgumentException) {
            // A patch that does not decode as a node has no end to follow; validation reports it.
            after
        }

    private fun followOne(before: NodeSpec, oldIndex: Int, node: NodeSpec, index: Int): NodeSpec {
        val build = node.builds[index] as Build.Change
        val path = build.path?.let(MotionPath::parse) ?: return node
        val followed = newEnd(path, before, oldIndex, node, index)?.let { movedEnd(path, it) }
        val from = JsonMergePatch.resolveNodeBeforeBuild(node, index).rotation
        // Without an offset, or on a path without length, the element keeps the pose it starts with, so its end turns with its start.
        val turned = build.alignToPath && (build.alignOffset == null || path.length == 0.0) &&
            from != JsonMergePatch.resolveNodeBeforeBuild(before, oldIndex).rotation
        if (followed == null && !turned) return node
        var set = build.set
        if (build.alignToPath) {
            val end = PathAlignment.alignedEndDeg(followed ?: path, from, build.alignOffset)
            set = JsonObject(set + ("rotation" to JsonPrimitive(round2(end))))
        }
        val builds = node.builds.toMutableList()
        builds[index] = build.copy(path = followed?.toSvg() ?: build.path, set = set)
        return node.copy(builds = builds)
    }

    /**
     * Where the edit puts the end of [path], or null when it did not change the move. When only the stage
     * knows where the move starts or ends, the end of the path goes as far as the edit moved the other side.
     */
    private fun newEnd(path: MotionPath, before: NodeSpec, oldIndex: Int, node: NodeSpec, index: Int): MotionPath.Point? {
        val oldStart = JsonMergePatch.resolveNodeBeforeBuild(before, oldIndex)
        val oldEnd = JsonMergePatch.resolveNodeAfterBuild(before, oldIndex)
        val start = JsonMergePatch.resolveNodeBeforeBuild(node, index)
        val end = JsonMergePatch.resolveNodeAfterBuild(node, index)
        val was = moveBetween(oldStart, oldEnd)
        val now = moveBetween(start, end)
        if (now != null || was != null) return now.takeIf { it != was }
        val startShift = shiftOf(oldStart, start) ?: return null
        val endShift = shiftOf(oldEnd, end) ?: return null
        if (startShift == endShift) return null
        return MotionPath.Point(path.end.x + endShift.x - startShift.x, path.end.y + endShift.y - startShift.y)
    }

    /** How far an edit moved a place, or null when it changed a place that only the stage knows. */
    private fun shiftOf(old: NodeSpec, new: NodeSpec): MotionPath.Point? {
        val from = old.frame.explicitPosition
        val to = new.frame.explicitPosition
        if (from != null && to != null) return MotionPath.Point(to.x - from.x, to.y - from.y)
        return if (old.align == new.align && old.frame == new.frame) MotionPath.Point(0.0, 0.0) else null
    }

    /** [path] with its end on [now], or null when the end is there. */
    private fun movedEnd(path: MotionPath, now: MotionPath.Point): MotionPath? {
        if (abs(path.end.x - now.x) <= SAME_END && abs(path.end.y - now.y) <= SAME_END) return null
        val lastAnchor = MotionPathEditing.anchorIndexOf(path, path.segments.lastIndex)
        return MotionPathEditing.moveAnchor(path, lastAnchor, MotionPath.Point(round2(now.x), round2(now.y)))
    }

    /** The indices of the builds with a `path`, in the order they play. */
    private fun pathBuildIndices(node: NodeSpec): List<Int> =
        node.builds.indices
            .filter { (node.builds[it] as? Build.Change)?.path != null }
            .sortedBy { node.builds[it].beat }

    /**
     * How far a build moves a node that is [start] before it and [end] after it. `null` when the node
     * leaves or reaches a place that its alignment gives: only the stage knows where that is.
     */
    internal fun moveBetween(start: NodeSpec, end: NodeSpec): MotionPath.Point? {
        val startAligned = start.frame.explicitPosition == null
        val endAligned = end.frame.explicitPosition == null
        if (startAligned != endAligned || (startAligned && start.align != end.align)) return null
        val startX = start.frame?.x ?: 0.0
        val startY = start.frame?.y ?: 0.0
        return MotionPath.Point((end.frame?.x ?: startX) - startX, (end.frame?.y ?: startY) - startY)
    }

    private fun round2(v: Double): Double = round(v * 100.0) / 100.0
}
