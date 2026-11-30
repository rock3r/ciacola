package dev.sebastiano.ciacola.document.render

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
