package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import kotlin.math.abs

/**
 * Moves the playhead to a build step that shows an element with [loop], so the loop's timeline never
 * scrubs something the stage does not show. When the presented build step shows it already, nothing
 * moves. Else the slide is the presented one when it has the loop, or the nearest one that has it (the
 * earlier of two at the same distance), on its first build step with the element on the stage.
 *
 * Call this before the loop timeline opens: the stage ends a running playback on a seek only while no
 * loop timeline is open.
 */
internal fun DocumentTimelineController.showLoopOnStage(loop: DocumentTimelineTrackRef.LoopTrackBar) {
    val (scene, beat) = stageTargetFor(loop) ?: return
    val target = snapshot.snapshot.eventBeats.firstOrNull { it.sceneIndex == scene && it.frameIndex == beat } ?: return
    if (scene != currentPresentedSceneIndex) {
        // As for a click on a header: an element of the slide that goes away does not stay selected. The
        // stage would drop it later, and the loop's selection with it.
        highlightedNodeId = null
        onSelectedNodeChanged?.invoke(null)
    }
    seekToMs(target.timeMs, allowCrossSlide = true)
}

/** The slide and the build step to go to, or `null` when the stage shows [loop] now, or no step ever does. */
private fun DocumentTimelineController.stageTargetFor(loop: DocumentTimelineTrackRef.LoopTrackBar): Pair<Int, Int>? {
    // A return slide shows its hub's elements, and the deck stores it without them.
    val slides = withReturnSlideElements(store.document).slides.filter { !it.skipped }
    val presented = currentPresentedSceneIndex
    for (scene in loop.sceneIndices.sortedWith(compareBy({ abs(it - presented) }, { it }))) {
        val slide = slides.getOrNull(scene) ?: continue
        val owners = slide.nodes.chainsTo { node ->
            if (loop.perNode) slide.id == loop.slideId && node.id == loop.nodeId else node.specimen?.ref == loop.specimenRef
        }
        fun shows(beat: Int) = owners.any { it.isOnStage(beat) }
        if (scene == presented && shows(currentPresentedBeatIndex)) return null
        val beat = slide.beats.indices.firstOrNull(::shows) ?: continue
        return scene to beat
    }
    return null
}

/** Every node that [matches], each with the containers around it, from the outermost one to the node itself. */
private fun List<NodeSpec>.chainsTo(matches: (NodeSpec) -> Boolean): List<List<NodeSpec>> = flatMap { node ->
    val inside = node.children.chainsTo(matches).map { listOf(node) + it }
    if (matches(node)) listOf(listOf(node)) + inside else inside
}

/** Whether the last node of this chain is there on [beat], with the containers around it. A loupe's builds drive only its lens. */
private fun List<NodeSpec>.isOnStage(beat: Int): Boolean = withIndex().all { (i, node) ->
    JsonMergePatch.isNodePresentAtBeat(node, beat) || (i < lastIndex && node.kind == NodeKind.Loupe)
}
