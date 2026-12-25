package dev.sebastiano.ciacola.document

/**
 * What a slide and the deck keep for copied elements outside the elements themselves, by the old ids:
 * the start that the author gave a build by hand (`beats[].stagger.manual`), and the settings of the
 * elements' own loops (`loopPeriodsMs` and `loopConfigs`). See [DeckStructureEdits.copiedNodeSettings].
 */
class CopiedNodeSettings private constructor(
    private val slideId: String,
    /** By element id, then by build step. */
    private val starts: Map<String, Map<Int, ManualStart>>,
    private val loopPeriodsMs: Map<String, Long>,
    private val loopConfigs: Map<String, LoopConfigSpec>,
) {
    /** A manual delay, and the index of the build that it moves. */
    private data class ManualStart(val buildIndex: Int, val delayMs: Int)

    /**
     * The manual delays of the [pasted] elements, by build step and new id. [originals] are the elements
     * as they were copied, [copyIds] has the new id of each one that was pasted, and [lastStep] is the
     * last build step of the slide.
     */
    internal fun startsByStep(
        originals: List<NodeSpec>,
        pasted: List<NodeSpec>,
        copyIds: Map<String, String>,
        lastStep: Int,
    ): Map<Int, Map<String, Int>> {
        if (starts.isEmpty()) return emptyMap()
        val pastedById = SegmentStaggerOrdering.flattenSlideNodes(pasted).associate { it.node.id to it.node }
        val result = HashMap<Int, MutableMap<String, Int>>()
        for ((original) in SegmentStaggerOrdering.flattenSlideNodes(originals)) {
            val ownStarts = starts[original.id] ?: continue
            val copy = copyIds[original.id]?.let { pastedById[it] } ?: continue
            for ((step, delayMs) in movedStarts(original, copy, ownStarts, lastStep)) {
                result.getOrPut(step) { HashMap() }[copy.id] = delayMs
            }
        }
        return result
    }

    /**
     * The delays of [copy] by step. A delay follows the build that it moves, also to another step. It goes
     * when that build is gone, or when another build now plays before it on its step.
     */
    private fun movedStarts(original: NodeSpec, copy: NodeSpec, ownStarts: Map<Int, ManualStart>, lastStep: Int): Map<Int, Int> {
        // The builds of the copy are those of the original that fit on the slide, in the same order.
        val keptIndices = original.builds.indices.filter { index ->
            DeckStructureAuthoringEdits.clampedBuild(original, original.builds[index], lastStep) != null
        }
        val moved = HashMap<Int, Int>()
        for (step in 0..lastStep) {
            val index = SegmentPlanner.firstPlannedBuildOn(copy, step, lastStep) ?: continue
            val originalIndex = keptIndices.getOrNull(index) ?: continue
            val build = original.builds[originalIndex]
            // A chart that builds in over several steps can also have a delay on a step after its first.
            val start = ownStarts[if (copy.builds[index].beat == step) build.beat else step] ?: continue
            if (start.buildIndex != originalIndex) continue
            // The planner ignores the delay of a build that starts after another one. When the copy no
            // longer does, the delay must not start to count.
            if (build.after != null && copy.builds[index].after == null) continue
            moved[step] = start.delayMs
        }
        return moved
    }

    /** [document] with the loop settings for the copies on [targetSlideId], whose last build step is [lastStep]. */
    internal fun addLoopsTo(document: DeckDocument, targetSlideId: String, copyIds: Map<String, String>, lastStep: Int): DeckDocument {
        if (loopPeriodsMs.isEmpty() && loopConfigs.isEmpty()) return document
        val configs = loopConfigs.copiedLoops(slideId, targetSlideId) { copyIds[it] }.mapValues { (_, config) ->
            // A step past the last one means the last one. Say so, or a step added later would move the start.
            val start = config.start
            val beat = start?.beat
            if (beat != null && beat > lastStep) config.copy(start = start.copy(beat = lastStep)) else config
        }
        return document.copy(
            loopPeriodsMs = document.loopPeriodsMs + loopPeriodsMs.copiedLoops(slideId, targetSlideId) { copyIds[it] },
            loopConfigs = document.loopConfigs + configs,
        )
    }

    companion object {
        /** No settings. */
        val None: CopiedNodeSettings = CopiedNodeSettings("", emptyMap(), emptyMap(), emptyMap())

        /** The settings of [nodeIds] on [slideId] and of the elements inside them. */
        internal fun of(document: DeckDocument, slideId: String, nodeIds: Set<String>): CopiedNodeSettings {
            val slide = document.slides.firstOrNull { it.id == slideId } ?: return None
            val nodes = SegmentStaggerOrdering.flattenSlideNodes(slide.nodes)
                .filter { entry -> entry.node.id in nodeIds || entry.ancestors.any { it.id in nodeIds } }
                .map { it.node }
            val copiedIds = nodes.mapTo(HashSet()) { it.id }
            return CopiedNodeSettings(
                slideId = slideId,
                starts = nodes.associate { it.id to startsOf(slide, it) }.filterValues { it.isNotEmpty() },
                loopPeriodsMs = document.loopPeriodsMs.copiedLoops(slideId, slideId) { id -> id.takeIf { it in copiedIds } },
                loopConfigs = document.loopConfigs.copiedLoops(slideId, slideId) { id -> id.takeIf { it in copiedIds } },
            )
        }

        private fun startsOf(slide: SlideSpec, node: NodeSpec): Map<Int, ManualStart> {
            val result = HashMap<Int, ManualStart>()
            slide.beats.forEachIndexed { step, beat ->
                val delayMs = beat.stagger?.manual?.get(node.id)
                val buildIndex = if (delayMs != null) SegmentPlanner.firstPlannedBuildOn(node, step, slide.beats.lastIndex) else null
                if (delayMs != null && buildIndex != null) result[step] = ManualStart(buildIndex, delayMs)
            }
            return result
        }
    }
}
