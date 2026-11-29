package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.LoopConfigSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec

internal data class CachedLoopDecl(
    val loopId: String,
    val specimenRef: String,
    val nodeId: String,
    val loopName: String,
    val label: String,
    val defaultPeriodMs: Long,
    val perNode: Boolean,
    val pauseMs: Long,
    val iterations: Int?,
)

internal fun collectSlideLoops(
    slide: SlideSpec,
    nodesById: Map<String, NodeSpec>,
    specimens: DeckSpecimenRegistry,
): List<CachedLoopDecl> {
    val out = mutableListOf<CachedLoopDecl>()
    for (node in nodesById.values) {
        val sp = node.specimen ?: continue
        val decl = specimens.find(sp.ref) ?: continue
        for (loop in decl.loops) {
            out += CachedLoopDecl(
                loopId = loop.loopId(sp.ref, slide.id, node.id),
                specimenRef = sp.ref,
                nodeId = node.id,
                loopName = loop.name,
                label = loop.label,
                defaultPeriodMs = loop.periodMs,
                perNode = loop.perNode,
                pauseMs = loop.pauseMs,
                iterations = loop.iterations,
            )
        }
    }
    return out
}

/**
 * Emits specimen loop tracks spanning a slide plus its incoming/outgoing transitions, merging
 * contiguous or overlapping blocks when a shared loop persists across adjacent slides.
 */
internal fun appendSlideLoopTracks(
    document: DeckDocument,
    slide: SlideSpec,
    sceneIdx: Int,
    loopDecls: List<CachedLoopDecl>,
    loopStartMs: Int,
    loopEndMs: Int,
    loopSceneIndices: Map<String, Set<Int>>,
    sharedLoopRowIndices: MutableMap<String, Int>,
    trackRows: MutableList<TimelineTrackRow>,
    trackRefsByTrackId: MutableMap<String, DocumentTimelineTrackRef>,
) {
    val seenSharedOnSlide = HashSet<String>()
    for (loop in loopDecls) {
        if (!loop.perNode && !seenSharedOnSlide.add(loop.loopId)) continue
        val effectivePeriod = document.loopPeriodsMs[loop.loopId] ?: loop.defaultPeriodMs
        val trackId = "doc:loop:${loop.loopId}"
        val spanMs = (loopEndMs - loopStartMs).coerceAtLeast(1)
        val existingRowIdx = if (!loop.perNode) sharedLoopRowIndices[loop.loopId] else null
        if (existingRowIdx != null) {
            val existingRow = trackRows[existingRowIdx]
            val prevBlock = existingRow.blocks.lastOrNull()
            if (prevBlock != null && loopStartMs <= prevBlock.startMs + prevBlock.durationMs) {
                val mergedEnd = maxOf(prevBlock.startMs + prevBlock.durationMs, loopEndMs)
                val mergedBlock = prevBlock.copy(
                    durationMs = (mergedEnd - prevBlock.startMs).coerceAtLeast(1),
                    endSceneIndex = sceneIdx,
                )
                trackRows[existingRowIdx] = existingRow.copy(
                    blocks = existingRow.blocks.dropLast(1) + mergedBlock,
                )
            } else {
                val block = TimelineBlockBar(
                    id = "$trackId#${existingRow.blocks.size}",
                    trackId = trackId,
                    label = "${loop.label} (${effectivePeriod}ms)",
                    category = TrackCategory.LoopSubComp,
                    sceneIndex = sceneIdx,
                    endSceneIndex = sceneIdx,
                    triggerBeatInScene = 0,
                    startMs = loopStartMs,
                    durationMs = spanMs,
                    loopId = loop.loopId,
                    loopPeriodMs = effectivePeriod,
                )
                trackRows[existingRowIdx] = existingRow.copy(blocks = existingRow.blocks + block)
            }
            continue
        }
        val cfg = document.loopConfigs[loop.loopId]
        val effectivePause = (cfg?.pauseMs ?: loop.pauseMs).coerceIn(0L, (effectivePeriod - 1L).coerceAtLeast(0L))
        val effectiveIterations = LoopConfigSpec.resolveIterations(cfg, loop.iterations)
        val ref = DocumentTimelineTrackRef.LoopTrackBar(
            trackId = trackId,
            loopId = loop.loopId,
            specimenRef = loop.specimenRef,
            slideId = slide.id,
            sceneIndex = sceneIdx,
            nodeId = loop.nodeId,
            loopName = loop.loopName,
            label = loop.label,
            defaultPeriodMs = loop.defaultPeriodMs,
            effectivePeriodMs = effectivePeriod,
            perNode = loop.perNode,
            sceneIndices = loopSceneIndices[loop.loopId]?.toSet() ?: setOf(sceneIdx),
            defaultPauseMs = loop.pauseMs,
            effectivePauseMs = effectivePause,
            defaultIterations = loop.iterations,
            effectiveIterations = effectiveIterations,
        )
        val block = TimelineBlockBar(
            id = "$trackId#0",
            trackId = trackId,
            label = "${loop.label} (${effectivePeriod}ms)",
            category = TrackCategory.LoopSubComp,
            sceneIndex = sceneIdx,
            endSceneIndex = sceneIdx,
            triggerBeatInScene = 0,
            startMs = loopStartMs,
            durationMs = spanMs,
            loopId = loop.loopId,
            loopPeriodMs = effectivePeriod,
        )
        val rowIdx = trackRows.size
        trackRows += TimelineTrackRow(
            trackId = trackId,
            label = "Loop · ${loop.label}",
            category = TrackCategory.LoopSubComp,
            sceneIndex = if (loop.perNode) sceneIdx else null,
            blocks = listOf(block),
        )
        if (!loop.perNode) {
            sharedLoopRowIndices[loop.loopId] = rowIdx
        }
        trackRefsByTrackId[trackId] = ref
    }
}
