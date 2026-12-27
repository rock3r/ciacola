package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.JsonObject

/**
 * Works out where the steps and the builds of a slide went in an edit, from the slide before and after it.
 *
 * Steps have no id. An edit in Studio keeps the [BeatSpec] object of every step that it does not
 * change, and so do undo and redo, so the objects themselves tell the steps apart. Equal content does
 * not: two empty steps are equal. Do not use this for a deck that was read from its file again.
 */
object SlideStepMoves {

    /** Where a build is after an edit. [index] is null when it is gone, or not to be told from the others. */
    data class BuildPlace(val index: Int?, val beat: Int?)

    /**
     * The new step of each step of [before], or null when it cannot be told. A removed step gives the
     * step that took its content over: the one before it, as in [DeckStructureEdits.deleteBeat].
     */
    fun steps(before: SlideSpec, after: SlideSpec): List<Int>? {
        val old = before.beats
        val new = after.beats
        if (old.isEmpty() || new.isEmpty()) return null
        if (old.size == new.size) return old.indices.toList()
        val shorter = minOf(old.size, new.size)
        var head = 0
        while (head < shorter && old[head] === new[head]) head++
        var tail = 0
        while (tail < shorter - head && old[old.lastIndex - tail] === new[new.lastIndex - tail]) tail++
        val changedOld = old.size - head - tail
        val changedNew = new.size - head - tail
        val target = when {
            // Steps were taken out without a trace, as when an added step is undone.
            changedNew == 0 -> (head - 1).coerceAtLeast(0)
            // Steps were added, a step was split (it stays the first part), or steps were merged into one.
            changedOld <= 1 || changedNew == 1 -> head
            else -> return null
        }
        return old.indices.map { step ->
            when {
                step < head -> step
                step >= old.size - tail -> step + new.size - old.size
                else -> target
            }
        }
    }

    /** Where build [buildIndex] of [nodeId] is after the edit, or null when it cannot be told. */
    fun buildPlace(before: SlideSpec, after: SlideSpec, nodeId: String, buildIndex: Int): BuildPlace? {
        val steps = steps(before, after) ?: return null
        val old = buildsOf(before, nodeId) ?: return null
        if (buildIndex !in old.indices) return null
        val new = buildsOf(after, nodeId) ?: return BuildPlace(index = null, beat = null)
        val index = matchBuilds(old, new, steps)[buildIndex]
        return BuildPlace(index, index?.let { new[it].beat })
    }

    /**
     * The new index of each of the [old] builds. The surest signs go first for all builds, so that a
     * removed build does not take the place of an equal one that stays: the same object, the same id,
     * equal content on the same step, and then equal content on any step. When a move before it goes or
     * changes place, a move gets another path to the same end ([MotionPathEnds]). So moves are at last
     * compared without their path, but only a move that has no other like it is found that way.
     */
    private fun matchBuilds(old: List<Build>, new: List<Build>, steps: List<Int>): Array<Int?> {
        val match = arrayOfNulls<Int>(old.size)
        val free = new.indices.toMutableList()
        val signs = listOf<(Build, Build) -> Boolean>(
            { was, now -> was === now },
            { was, now -> was.id != null && was.id == now.id },
            { was, now -> now.beat == steps.getOrNull(was.beat) && now.content() == was.content() },
            { was, now -> now.content() == was.content() },
        )
        for (sign in signs) {
            old.forEachIndexed { i, build ->
                if (match[i] != null) return@forEachIndexed
                val found = free.firstOrNull { sign(build, new[it]) } ?: return@forEachIndexed
                match[i] = found
                free.remove(found)
            }
        }
        val movesWithoutPath = listOf<(Build, Build) -> Boolean>(
            { was, now -> now.beat == steps.getOrNull(was.beat) && was.moveContent()?.let { it == now.moveContent() } == true },
            { was, now -> was.moveContent()?.let { it == now.moveContent() } == true },
        )
        for (sign in movesWithoutPath) {
            val pairs = match.indices.filter { match[it] == null }.flatMap { i -> free.filter { sign(old[i], new[it]) }.map { i to it } }
            for ((i, found) in pairs) {
                if (pairs.count { it.first == i || it.second == found } > 1) continue
                match[i] = found
                free.remove(found)
            }
        }
        // One build left on each side: the edit changed its settings, or made it another kind of build.
        val left = match.indices.filter { match[it] == null }
        if (left.size == 1 && free.size == 1) {
            match[left.single()] = free.single()
            return match
        }
        // Several builds changed, or pasted ones replaced them: as many of a kind as before keep their order.
        for ((kind, was) in left.groupBy { old[it]::class }) {
            val now = free.filter { new[it]::class == kind }
            if (was.size == now.size) was.zip(now).forEach { (from, to) -> match[from] = to }
        }
        return match
    }

    /** The build without the parts that a step edit sets on its own. */
    private fun Build.content(): Build = withBeat(0).withAfter(null).withId(null)

    /** The [content] of a move without what [MotionPathEnds] sets: its path, and the end rotation of one that aligns to it. */
    private fun Build.moveContent(): Build? = (content() as? Build.Change)?.takeIf { it.path != null }?.let {
        it.copy(path = "", set = if (it.alignToPath) JsonObject(it.set - "rotation") else it.set)
    }

    private fun buildsOf(slide: SlideSpec, nodeId: String): List<Build>? =
        SegmentStaggerOrdering.flattenSlideNodes(slide.nodes).firstOrNull { it.node.id == nodeId }?.node?.builds
}
