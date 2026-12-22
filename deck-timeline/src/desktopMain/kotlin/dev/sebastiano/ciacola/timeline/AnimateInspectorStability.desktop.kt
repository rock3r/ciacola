package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SnapshotMutationPolicy
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.TrackPlan

/*
 * A bar drag on the Timeline edits the document on every pointer move: it writes the dragged build's
 * delay (or its step's hand-placed offset), and the planner moves the build and every later one. The
 * Animate inspector shows that build, but apart from the Delay field, nothing it shows depends on
 * those times. So the inspector composes from values that leave the times out:
 *
 * - The selected build's or transition bar's track ref is compared without its times
 *   ([BuildTrackTimesPolicy]). So are the refs of several selected rows.
 * - The inspected node is compared without its builds' delays ([NodeBuildDelaysPolicy]).
 * - Other facts are worked out in derived states, so an equal result recomposes nothing.
 *
 * A derived state with one of these policies keeps its earlier value while the new one is
 * equivalent. So a section must never show a time, or write one back, from these values. The Delay
 * field reads its value from the live document in a derived state of its own, and a transition
 * bar's Start field reads the live plan ([liveTrackRef]).
 */

/**
 * [ref] with its times left out: where its plan starts and when its step or transition starts. A
 * drag changes these on every move. The duration, the curve and the pieces stay, because they are
 * relative to the bar's own start and the inspector shows them. This applies to slide builds and to
 * transition bars. Other refs stay as they are, so their sections recompose on any change, as before.
 */
internal fun DocumentTimelineTrackRef.withoutBuildTimes(): DocumentTimelineTrackRef = when (this) {
    is DocumentTimelineTrackRef.SlideBuildTrack -> copy(segmentStartMs = 0, trackPlan = trackPlan.withoutStart())
    is DocumentTimelineTrackRef.TransitionTrackBar -> copy(segmentStartMs = 0, trackPlan = trackPlan.withoutStart())
    else -> this
}

private fun TrackPlan.withoutStart(): TrackPlan = copy(startMs = 0, endMs = durationMs, dependencyEndMs = 0)

/** Equal refs, or two refs of the same bar that differ only in their times ([withoutBuildTimes]). */
internal fun sameIgnoringBuildTimes(a: DocumentTimelineTrackRef?, b: DocumentTimelineTrackRef?): Boolean = when {
    a == b -> true
    a is DocumentTimelineTrackRef.SlideBuildTrack && b is DocumentTimelineTrackRef.SlideBuildTrack ->
        a.withoutBuildTimes() == b.withoutBuildTimes()
    a is DocumentTimelineTrackRef.TransitionTrackBar && b is DocumentTimelineTrackRef.TransitionTrackBar ->
        a.withoutBuildTimes() == b.withoutBuildTimes()
    else -> false
}

/** Equal lists of refs, or lists whose refs differ only in their times; see [sameIgnoringBuildTimes]. */
internal fun sameIgnoringBuildTimes(a: List<DocumentTimelineTrackRef>, b: List<DocumentTimelineTrackRef>): Boolean =
    a == b || (a.size == b.size && a.indices.all { sameIgnoringBuildTimes(a[it], b[it]) })

/** Keeps a slide build's or transition bar's track ref while only its times change; see [withoutBuildTimes]. */
internal object BuildTrackTimesPolicy : SnapshotMutationPolicy<DocumentTimelineTrackRef?> {
    override fun equivalent(a: DocumentTimelineTrackRef?, b: DocumentTimelineTrackRef?): Boolean = sameIgnoringBuildTimes(a, b)
}

/** [this] build with [delayMs] in place of its own delay. A build without a delay stays as it is. */
internal fun Build.withDelayMs(delayMs: Int?): Build = when (this) {
    is Build.Enter -> copy(delayMs = delayMs)
    is Build.Exit -> copy(delayMs = delayMs)
    is Build.Emphasis -> copy(delayMs = delayMs)
    is Build.Change -> copy(delayMs = delayMs)
    is Build.Sim -> copy(delayMs = delayMs)
    is Build.Playback -> this
}

/** Equal nodes, or nodes whose builds differ only in their delays. */
internal fun sameIgnoringBuildDelays(a: NodeSpec?, b: NodeSpec?): Boolean {
    if (a == b) return true
    if (a == null || b == null || a.builds.size != b.builds.size) return false
    for (i in a.builds.indices) {
        val x = a.builds[i]
        val y = b.builds[i]
        if (x != y && x.withDelayMs(y.delayMs) != y) return false
    }
    return a.copy(builds = b.builds) == b
}

/** Keeps the inspected node while only its builds' delays change; see [sameIgnoringBuildDelays]. */
internal object NodeBuildDelaysPolicy : SnapshotMutationPolicy<NodeSpec?> {
    override fun equivalent(a: NodeSpec?, b: NodeSpec?): Boolean = sameIgnoringBuildDelays(a, b)
}

/**
 * The node [nodeId] on slide [slideId], read in a derived state: a section that reads it recomposes
 * when the node changes, but not when only its builds' delays change ([NodeBuildDelaysPolicy]). Do
 * not show or write back a build's delay from it.
 */
@Composable
internal fun rememberInspectedNode(controller: DocumentTimelineController, slideId: String, nodeId: String): NodeSpec? =
    remember(controller, slideId, nodeId) {
        derivedStateOf(NodeBuildDelaysPolicy) {
            DocumentTimelineMutationSupport.findNodeOnSlide(controller.store.document, slideId, nodeId)
        }
    }.value

/** The slide build ref the timeline has for build [buildIndex] of [nodeId] on [slideId] now, if any. */
internal fun liveBuildTrackRef(
    controller: DocumentTimelineController,
    slideId: String,
    nodeId: String,
    buildIndex: Int,
): DocumentTimelineTrackRef.SlideBuildTrack? = controller.snapshot.trackRefsByTrackId.values.firstOrNull {
    it is DocumentTimelineTrackRef.SlideBuildTrack && it.slideId == slideId && it.nodeId == nodeId && it.buildIndex == buildIndex
} as DocumentTimelineTrackRef.SlideBuildTrack?

/** [ref] as the current plan has it, with its current times; `null` once the plan has no such track. */
internal fun DocumentTimelineController.liveRefOf(ref: DocumentTimelineTrackRef.SlideBuildTrack): DocumentTimelineTrackRef.SlideBuildTrack? =
    snapshot.trackRefsByTrackId[ref.trackId] as? DocumentTimelineTrackRef.SlideBuildTrack

/** [ref] as the current plan has it, with its current times; [ref] itself once the plan has no such track. */
internal fun DocumentTimelineController.liveTrackRef(ref: DocumentTimelineTrackRef): DocumentTimelineTrackRef =
    snapshot.trackRefsByTrackId[ref.trackId] ?: ref

/** [ref] as the current plan has it, with its current times; [ref] itself once the plan has no such bar. */
internal fun DocumentTimelineController.liveTransitionRef(
    ref: DocumentTimelineTrackRef.TransitionTrackBar,
): DocumentTimelineTrackRef.TransitionTrackBar =
    snapshot.trackRefsByTrackId[ref.trackId] as? DocumentTimelineTrackRef.TransitionTrackBar ?: ref

/** The plan of the bar [this] refers to; `null` for a loop, which has no plan of its own. */
internal val DocumentTimelineTrackRef.barPlan: TrackPlan?
    get() = when (this) {
        is DocumentTimelineTrackRef.SlideBuildTrack -> trackPlan
        is DocumentTimelineTrackRef.SpecimenTrackBar -> trackPlan
        is DocumentTimelineTrackRef.TransitionTrackBar -> trackPlan
        is DocumentTimelineTrackRef.LoopTrackBar -> null
    }
