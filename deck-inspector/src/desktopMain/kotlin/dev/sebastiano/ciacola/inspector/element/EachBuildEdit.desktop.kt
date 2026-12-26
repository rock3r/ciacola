package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MotionPathEnds
import dev.sebastiano.ciacola.document.NodeSpec
import kotlinx.serialization.json.JsonObject

/** This node on its first step, and after each `change` build on a later step, in the order they play. */
internal fun NodeSpec.eachBuildState(): List<NodeSpec> =
    listOf(JsonMergePatch.resolveNodeAtBeat(this, 0)) + changesAfter(0).map { JsonMergePatch.resolveNodeAfterBuild(this, it) }

/**
 * Edits [node] on [firstBeat] and after each later `change` build, so two changes on one step are both
 * edited. [patch] gets the node as it was there, and as it is now: a value that is written on one build
 * reaches the later ones. It returns what to write there, or `null` for nothing. `isFirst` is true on
 * [firstBeat].
 */
internal fun editEachBuild(
    node: NodeSpec,
    anchorBeats: Set<Int>,
    firstBeat: Int = 0,
    patch: (was: NodeSpec, now: NodeSpec, isFirst: Boolean) -> JsonObject?,
): NodeSpec {
    val first = JsonMergePatch.resolveNodeAtBeat(node, firstBeat)
    val start = patch(first, first, true)?.let { JsonMergePatch.applyEditAtBeat(node, firstBeat, it, anchorBeats) } ?: node
    // An edit can remove or add a change on [firstBeat], but the later changes keep their order.
    return node.changesAfter(firstBeat).foldIndexed(start) { position, result, was ->
        val index = result.changesAfter(firstBeat)[position]
        val now = JsonMergePatch.resolveNodeAfterBuild(result, index)
        patch(JsonMergePatch.resolveNodeAfterBuild(node, was), now, false)?.let { withChangeEdit(result, index, it) } ?: result
    }
}

/** Edits [node] on [onlyBeat], or on every build when it is `null`: see [editEachBuild]. */
internal fun editBuilds(
    node: NodeSpec,
    onlyBeat: Int?,
    anchorBeats: Set<Int>,
    patch: (was: NodeSpec, now: NodeSpec) -> JsonObject?,
): NodeSpec {
    if (onlyBeat == null) return editEachBuild(node, anchorBeats) { was, now, _ -> patch(was, now) }
    val shown = JsonMergePatch.resolveNodeAtBeat(node, onlyBeat)
    return patch(shown, shown)?.let { JsonMergePatch.applyEditAtBeat(node, onlyBeat, it, anchorBeats) } ?: node
}

/** The index of each `change` build on a step after [beat], in the order they play. */
internal fun NodeSpec.changesAfter(beat: Int): List<Int> =
    builds.indices.filter { builds[it] is Build.Change && builds[it].beat > beat }.sortedBy { builds[it].beat }

/**
 * Writes [patch] to the `change` build at [index], which is on a later step than the first. A new place
 * there is also where the next move starts, so the motion paths of the later builds follow it too.
 */
internal fun withChangeEdit(node: NodeSpec, index: Int, patch: JsonObject): NodeSpec {
    val beat = node.builds[index].beat
    // An edit goes to the last change of a step, so the changes that follow on this step are left out for it.
    val upToChange = node.builds.filterIndexed { i, build -> i <= index || build.beat != beat || build !is Build.Change }
    val edited = JsonMergePatch.applyEditAtBeat(node.copy(builds = upToChange), beat, patch).builds[index] as Build.Change
    if ("frame" !in patch && "rotation" !in patch) return node.copy(builds = node.builds.toMutableList().also { it[index] = edited })
    // With its old path, because [MotionPathEnds] moves the end of every path once.
    val withOldPath = edited.copy(path = (node.builds[index] as Build.Change).path)
    return MotionPathEnds.follow(node, node.copy(builds = node.builds.toMutableList().also { it[index] = withOldPath }))
}
