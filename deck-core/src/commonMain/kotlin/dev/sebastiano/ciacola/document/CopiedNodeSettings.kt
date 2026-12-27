package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.JsonObject

/**
 * What a slide and the deck keep for copied elements outside the elements themselves, by the old ids:
 * the start that the author gave a build by hand (`beats[].stagger.manual`), and the settings of the
 * elements' own loops (`loopPeriodsMs` and `loopConfigs`). For an element that a cut removes and a paste
 * brings back, also what the transitions and the return slides around it keep ([putBackOn]).
 * See [DeckStructureEdits.copiedNodeSettings].
 */
class CopiedNodeSettings private constructor(
    private val slideId: String,
    /** By element id, then by build step. */
    private val starts: Map<String, Map<Int, ManualStart>>,
    private val loopPeriodsMs: Map<String, Long>,
    private val loopConfigs: Map<String, LoopConfigSpec>,
    /** By the id of the slide that keeps them. */
    private val around: Map<String, SettingsAround> = emptyMap(),
) {
    /** What one slide keeps for the elements: on its transition ([text], [elements], [delays], [via]) and as [overrides]. */
    private class SettingsAround(
        val text: Map<String, TextMorphSpec>,
        val elements: Map<String, MagicMoveElementSpec>,
        val delays: Map<String, Int>,
        val via: String?,
        val overrides: Map<String, JsonObject>,
    )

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
        val keptIndices = DeckStructureAuthoringEdits.keptBuilds(original, lastStep).map { it.index }
        val moved = HashMap<Int, Int>()
        for (step in 0..lastStep) {
            val index = SegmentPlanner.firstPlannedBuildOn(copy, step, lastStep) ?: continue
            val originalIndex = keptIndices.getOrNull(index) ?: continue
            val build = original.builds[originalIndex]
            // A chart that builds in over several steps can also have a delay on a step after its first.
            val start = ownStarts[if (copy.builds[index].beat == step) build.beat else step] ?: continue
            if (start.buildIndex != originalIndex) continue
            // When the copy no longer waits for another element, an ignored delay must not start to count.
            if (!start.counts && copy.builds[index].after == null) continue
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

    /**
     * [document] with the settings that [withoutSettingsOf] removed for [backIds], the elements that are
     * on their slide again with their own ids. A setting that the deck has by now stays as it is.
     */
    internal fun putBackOn(document: DeckDocument, backIds: Set<String>): DeckDocument {
        if (around.isEmpty() || backIds.isEmpty()) return document
        val places = ShowingSlides(document, slideId)
        fun <V> Map<String, V>.withBack(saved: Map<String, V>): Map<String, V> =
            this + saved.filterKeys { it in backIds && it !in this }
        return document.copy(
            slides = document.slides.map { slide ->
                val saved = around[slide.id] ?: return@map slide
                val shows = slide.id in places.showing
                val leadsInto = slide.id in places.leadingInto
                val transition = slide.transition?.let { t ->
                    val manual = t.stagger?.manual.orEmpty()
                    val delays = if (shows || leadsInto) manual.withBack(saved.delays) else manual
                    t.copy(
                        via = t.via ?: saved.via?.takeIf { it in backIds && places.zoomsThroughHere(slide) },
                        text = if (leadsInto) t.text.withBack(saved.text) else t.text,
                        elements = if (leadsInto) t.elements.withBack(saved.elements) else t.elements,
                        stagger = if (delays == manual) t.stagger else (t.stagger ?: Stagger()).copy(manual = delays),
                    )
                }
                slide.copy(transition = transition, overrides = if (shows) slide.overrides.withBack(saved.overrides) else slide.overrides)
            },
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
                starts = nodes.associate { it.id to ManualStarts.of(document, slideId, it) }.filterValues { it.isNotEmpty() },
                loopPeriodsMs = document.loopPeriodsMs.copiedLoops(slideId, slideId) { id -> id.takeIf { it in copiedIds } },
                loopConfigs = document.loopConfigs.copiedLoops(slideId, slideId) { id -> id.takeIf { it in copiedIds } },
                around = settingsAround(document, slideId, copiedIds),
            )
        }

        private fun settingsAround(document: DeckDocument, slideId: String, ids: Set<String>): Map<String, SettingsAround> {
            val places = ShowingSlides(document, slideId)
            return document.slides.filter { it.id in places.showing || it.id in places.leadingInto }.associate { slide ->
                val transition = slide.transition
                slide.id to SettingsAround(
                    text = transition?.text.orEmpty().filterKeys { it in ids },
                    elements = transition?.elements.orEmpty().filterKeys { it in ids },
                    delays = transition?.stagger?.manual.orEmpty().filterKeys { it in ids },
                    via = transition?.via?.takeIf { it in ids && places.zoomsThroughHere(slide) },
                    overrides = slide.overrides.filterKeys { it in ids },
                )
            }
        }
    }
}
