package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SegmentPlan
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenDeclaration
import dev.sebastiano.ciacola.document.TrackHandle
import dev.sebastiano.ciacola.document.TrackKind

/**
 * The progress of each declared specimen track of [rawNode] at [clock]: the planned track while its
 * beat plays, otherwise 0 before the track's beat and 1 after it (a reprise always reads settled).
 */
internal fun buildSpecimenTrackEvaluator(
    rawNode: NodeSpec,
    specimenDecl: SpecimenDeclaration?,
    clock: DeckClock,
    slide: SlideSpec,
    segmentPlan: SegmentPlan,
    activeBuildBeat: Int?,
    restingBeat: Int?,
): (TrackHandle) -> Float {
    if (rawNode.kind != NodeKind.Specimen || specimenDecl == null) {
        return { 0f }
    }
    val overrides = rawNode.specimen?.tracks.orEmpty()
    val isPreEntrance = (clock.segment as? DocSegment.AtStart)?.slideId == slide.id ||
        (clock.segment as? DocSegment.Cross)?.toSlideId == slide.id
    return { handle ->
        val decl = specimenDecl.tracks.firstOrNull { it.name == handle.name }
        val override = overrides[handle.name]
        val targetBeat = override?.beat ?: decl?.beat ?: 0

        val planned = segmentPlan.tracks.firstOrNull {
            it.kind == TrackKind.SpecimenTrack &&
                it.nodeId == rawNode.id &&
                it.buildId == handle.name
        }

        val settled = slide.settledFromBeat
        when {
            settled != null -> if (targetBeat <= settled) 1f else 0f // A reprise: the hub's last beat, always.
            planned != null && activeBuildBeat == targetBeat -> planned.progressAt(clock.t)
            restingBeat != null -> {
                if (isPreEntrance && targetBeat == 0) 0f
                else if (restingBeat >= targetBeat) 1f else 0f
            }
            activeBuildBeat != null -> {
                when {
                    activeBuildBeat > targetBeat -> 1f
                    activeBuildBeat < targetBeat -> 0f
                    else -> 0f
                }
            }
            else -> 0f
        }
    }
}
