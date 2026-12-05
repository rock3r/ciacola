package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SegmentPlan
import dev.sebastiano.ciacola.document.TrackKind

/**
 * True when [rawNode]'s exit build at [exitIndex] has finished in [plan] at [tMs] and an enter build
 * after it on the node has started: the node is back, so the exit's end state (usually invisible)
 * no longer applies and the enter decides how it shows. A node's builds on one beat run in order, so
 * an exit then an enter on the same beat hide the node and bring it back.
 */
internal fun exitSupersededByLaterEnter(rawNode: NodeSpec, exitIndex: Int, plan: SegmentPlan, tMs: Float): Boolean {
    val exit = plan.tracks.firstOrNull { it.nodeId == rawNode.id && it.kind == TrackKind.Exit && it.buildIndex == exitIndex } ?: return false
    if (tMs < exit.endMs) return false
    return plan.tracks.any { it.nodeId == rawNode.id && it.kind == TrackKind.Enter && (it.buildIndex ?: -1) > exitIndex && tMs > it.startMs }
}

/**
 * Whether [rawNode] is on stage at [tMs], for [EvaluatedNodeFrame.isOnStage]. Resting on a step, or
 * with no build playing, the node is on stage unless it starts hidden. While builds play, the step
 * before sets the start state and [isOnStageDuringBuilds] applies the builds.
 */
internal fun isNodeOnStage(
    rawNode: NodeSpec,
    restingOrNoActiveBuild: Boolean,
    initiallyHidden: Boolean,
    activeBuildBeat: Int?,
    activeBuilds: List<Pair<Int, Build>>,
    plan: SegmentPlan,
    tMs: Float,
): Boolean = if (restingOrNoActiveBuild || activeBuildBeat == null) {
    !initiallyHidden
} else {
    isOnStageDuringBuilds(rawNode, activeBuilds, plan, tMs, onStageBefore = !DocumentMotionEvaluator.isHiddenAtBeat(rawNode.builds, activeBuildBeat - 1))
}

/**
 * Whether [rawNode] is on stage at [tMs] of a segment that plays [activeBuilds] (pairs of build
 * index and build, all on the step that plays). Studio uses this to hide the outline and stage hit
 * testing of a node that is not on stage; opacity plays no part.
 *
 * The node starts as [onStageBefore], its state on the step before. An Enter puts it on stage once
 * its progress is above 0, so the node is interactive for the whole build-in. An Exit takes it off
 * once its progress reaches 1, so the node stays interactive while it leaves. Progress comes from
 * [rawProgress], the function the renderer uses, so a zero-length build switches at the same time
 * the node appears or disappears. When both have happened, the later one decides; at the same time,
 * the later build in the list decides. A build without a track in [plan] counts as already played.
 */
internal fun isOnStageDuringBuilds(
    rawNode: NodeSpec,
    activeBuilds: List<Pair<Int, Build>>,
    plan: SegmentPlan,
    tMs: Float,
    onStageBefore: Boolean,
): Boolean {
    var onStage = onStageBefore
    var decidedAtMs = Int.MIN_VALUE
    var decidedByIndex = Int.MIN_VALUE
    for ((index, build) in activeBuilds) {
        val kind = when (build) {
            is Build.Enter -> TrackKind.Enter
            is Build.Exit -> TrackKind.Exit
            else -> continue
        }
        val track = plan.tracks.firstOrNull { it.nodeId == rawNode.id && it.kind == kind && build.id != null && it.buildId == build.id }
            ?: plan.tracks.firstOrNull { it.nodeId == rawNode.id && it.kind == kind && it.buildIndex == index }
        val atMs = when {
            track == null -> Int.MIN_VALUE
            kind == TrackKind.Enter -> track.startMs
            else -> track.endMs
        }
        // Same boundary as the renderer: an Enter has started once its progress is above 0, and an
        // Exit has finished once its progress reaches 1. This includes zero-length builds.
        val happened = when {
            track == null -> true
            kind == TrackKind.Enter -> rawProgress(tMs, track.startMs, track.durationMs) > 0f
            else -> rawProgress(tMs, track.startMs, track.durationMs) >= 1f
        }
        if (!happened) continue
        if (atMs > decidedAtMs || (atMs == decidedAtMs && index > decidedByIndex)) {
            onStage = kind == TrackKind.Enter
            decidedAtMs = atMs
            decidedByIndex = index
        }
    }
    return onStage
}
