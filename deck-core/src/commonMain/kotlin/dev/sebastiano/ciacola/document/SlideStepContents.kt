package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.presenter.sameStep

/**
 * The place in [after] of the Build Step that was at [step] in [before], after an edit or a reload that can have
 * added or removed steps. A step has no id, so it is found by its content: see [sameStep]. With as many steps as
 * before, an edit changed them in place, and the step keeps its number. `null` when the step cannot be found.
 */
fun stepAfterChange(before: SlideSpec, step: Int, after: SlideSpec): Int? = when {
    before.beats.size == after.beats.size -> step
    else -> sameStep(before.stepContents(), step, after.stepContents())
}

/** What each Build Step has, without what an edit of another step can rewrite; `null` for an empty step. */
private fun SlideSpec.stepContents(): List<Any?> {
    val builds = HashMap<Int, MutableList<Pair<String, Build>>>()
    fun visit(node: NodeSpec) {
        for (build in node.builds) builds.getOrPut(build.beat) { ArrayList() } += node.id to build.withoutLinks()
        node.children.forEach(::visit)
    }
    nodes.forEach(::visit)
    return beats.mapIndexed { index, beat ->
        val settings = beat.copy(stagger = beat.stagger?.copy(manual = emptyMap()))
        val played = builds[index].orEmpty()
        if (played.isEmpty() && settings == BeatSpec()) null else settings to played
    }
}

/** This build without its id, its step and `after`, which an edit of another build or step can rewrite. */
fun Build.withoutLinks(): Build = when (this) {
    is Build.Enter -> copy(id = null, beat = 0, after = null)
    is Build.Exit -> copy(id = null, beat = 0, after = null)
    is Build.Emphasis -> copy(id = null, beat = 0, after = null)
    is Build.Change -> copy(id = null, beat = 0, after = null)
    is Build.Playback -> copy(id = null, beat = 0)
    is Build.Sim -> copy(id = null, beat = 0)
}
