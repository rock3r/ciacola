package dev.sebastiano.ciacola.document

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
        return when {
            index != null -> BuildPlace(index, new[index].beat)
            new.size < old.size -> BuildPlace(index = null, beat = null)
            else -> null
        }
    }

    /**
     * The new index of each of the [old] builds. The surest signs go first for all builds, so that a
     * removed build does not take the place of an equal one that stays: the same object, the same id,
     * equal content on the same step, and then equal content on any step.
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
        // One build left on each side: the edit changed its settings.
        val left = match.indices.filter { match[it] == null }
        if (left.size == 1 && free.size == 1) match[left.single()] = free.single()
        return match
    }

    /** The build without the parts that a step edit sets on its own. */
    private fun Build.content(): Build = withBeat(0).withAfter(null).withId(null)

    private fun buildsOf(slide: SlideSpec, nodeId: String): List<Build>? =
        SegmentStaggerOrdering.flattenSlideNodes(slide.nodes).firstOrNull { it.node.id == nodeId }?.node?.builds
}
