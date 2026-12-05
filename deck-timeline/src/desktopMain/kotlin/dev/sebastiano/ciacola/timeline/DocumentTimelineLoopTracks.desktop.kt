package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.LoopConfigSpec
import dev.sebastiano.ciacola.document.LoopStartAnchor
import dev.sebastiano.ciacola.document.LoopStartSpec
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
 * Master-timeline time at which [loopId] starts (`loopConfigs[loopId].start`) on a slide that starts
 * to appear at [slideStartMs], whose incoming transition ends at [transitionEndMs], and whose beats
 * start at [beatStartsMs].
 */
internal fun DeckDocument.loopRunStartMs(
    loopId: String,
    slideStartMs: Int,
    transitionEndMs: Int,
    beatStartsMs: List<Int>,
): Int {
    val start = loopConfigs[loopId]?.start ?: return slideStartMs
    val anchorMs = when (start.after) {
        LoopStartAnchor.Slide -> slideStartMs
        LoopStartAnchor.TransitionEnd -> maxOf(slideStartMs, transitionEndMs)
        LoopStartAnchor.Beat ->
            beatStartsMs.getOrNull((start.anchorBeat ?: 0).coerceAtMost(beatStartsMs.lastIndex)) ?: transitionEndMs
    }
    return anchorMs + start.effectiveDelayMs.toInt()
}

/** Upper bound for a loop start delay; the same limit that validation and the player use. */
internal const val MAX_LOOP_START_DELAY_MS: Long = LoopStartSpec.MAX_DELAY_MS

/**
 * Start of the loop bar in [row] that gives the loop's origin at [timeMs]: the bar that contains
 * [timeMs]; else the next bar (so a loop that waits for its start, `loopConfigs[loopId].start`,
 * holds its first frame); else the last bar. `null` when the row has no bars. Outside every bar the
 * loop is not on stage, except while it waits for its start.
 */
fun loopBarOriginMs(row: TimelineTrackRow, timeMs: Long): Long? {
    val block = row.blocks.firstOrNull { timeMs in it.startMs.toLong()..(it.startMs + it.durationMs).toLong() }
        ?: row.blocks.firstOrNull { it.startMs.toLong() > timeMs }
        ?: row.blocks.lastOrNull()
    return block?.startMs?.toLong()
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
    transitionEndMs: Int,
    beatStartsMs: List<Int>,
    loopEndMs: Int,
    loopSceneIndices: Map<String, Set<Int>>,
    sharedLoopRowIndices: MutableMap<String, Int>,
    trackRows: MutableList<TimelineTrackRow>,
    trackRefsByTrackId: MutableMap<String, DocumentTimelineTrackRef>,
) {
    val seenSharedOnSlide = HashSet<String>()
    for (loop in loopDecls) {
        if (!loop.perNode && !seenSharedOnSlide.add(loop.loopId)) continue
        val runStartMs = document.loopRunStartMs(loop.loopId, loopStartMs, transitionEndMs, beatStartsMs)
            .coerceAtLeast(loopStartMs)
        val effectivePeriod = document.loopPeriodsMs[loop.loopId] ?: loop.defaultPeriodMs
        val trackId = "doc:loop:${loop.loopId}"
        val spanMs = (loopEndMs - runStartMs).coerceAtLeast(1)
        val existingRowIdx = if (!loop.perNode) sharedLoopRowIndices[loop.loopId] else null
        if (existingRowIdx != null) {
            val existingRow = trackRows[existingRowIdx]
            val prevBlock = existingRow.blocks.lastOrNull()
            // A shared loop carried over from the previous slide keeps running: its start does not apply.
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
                    startMs = runStartMs,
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
            start = cfg?.start,
        )
        val block = TimelineBlockBar(
            id = "$trackId#0",
            trackId = trackId,
            label = "${loop.label} (${effectivePeriod}ms)",
            category = TrackCategory.LoopSubComp,
            sceneIndex = sceneIdx,
            endSceneIndex = sceneIdx,
            triggerBeatInScene = 0,
            startMs = runStartMs,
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
            name = loop.label,
            kind = "Loop",
        )
        if (!loop.perNode) {
            sharedLoopRowIndices[loop.loopId] = rowIdx
        }
        trackRefsByTrackId[trackId] = ref
    }
}
