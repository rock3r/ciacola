package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Stagger

/**
 * [doc] with the own delay of [ref]'s build lowered to [delayMs], for a drag that moves [ref]'s bar only.
 *
 * A chart or table that builds in over several steps (`perBeat`) has a bar on each of them, and its one
 * delay counts on every step. So each other bar gets the time that the delay loses in the start of its
 * step (`beats[].stagger.manual`), and stays where it is. A bar that waits for another animation has no
 * such start, so it moves with the delay.
 *
 * [base] is the timeline before the drag. [doc] can have other bars of the same drag moved already.
 */
internal fun lowerBuildDelayOfOneBar(
    doc: DeckDocument,
    base: DocumentTimelineSnapshot,
    ref: DocumentTimelineTrackRef.SlideBuildTrack,
    delayMs: Int,
): DeckDocument {
    val support = DocumentTimelineMutationSupport
    val oldDelayMs = support.findBuildDelayMs(doc, ref)
    val lowered = support.updateBuildTimingDoc(doc, ref.slideId, ref.nodeId, ref.buildIndex, delayMs, null, null)
    val otherBars = base.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>().filter {
        it.slideId == ref.slideId && it.nodeId == ref.nodeId && it.buildIndex == ref.buildIndex &&
            it.beatIndex != ref.beatIndex && it.isUnsequenced
    }
    return otherBars.fold(lowered) { acc, bar ->
        support.updateBeatSpec(acc, bar.slideId, bar.beatIndex) { beat ->
            val stagger = beat.stagger ?: Stagger()
            val startMs = stagger.manual[bar.nodeId]
                ?: (bar.trackPlan.startMs - support.phaseDelayForBuild(doc, bar) - oldDelayMs)
            beat.copy(stagger = stagger.copy(manual = stagger.manual + (bar.nodeId to startMs + oldDelayMs - delayMs)))
        }
    }
}
