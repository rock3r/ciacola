package dev.sebastiano.ciacola.document

import androidx.compose.runtime.SnapshotMutationPolicy

/**
 * Compares documents and slides without the times that start their builds.
 *
 * A drag on a Timeline bar edits the document on every pointer move. It writes the dragged build's
 * own delay, or its step's stagger, phase or auto-advance timing. A drag on a transition bar writes
 * the slide transition's delay, or its stagger offset for one element. The Studio chrome on the stage
 * shows nothing that depends on these times. It composes from a document or slide read in a derived
 * state with [DocumentBuildTimingPolicy] or [SlideBuildTimingPolicy], so a drag does not recompose it.
 *
 * Such a derived state keeps its earlier value while only these times change. Never show a time or
 * write a node or slide back from that value: read the live document for those.
 */
object BuildTimingEquivalence {

    /** Whether [a] and [b] differ at most in the times that start their builds. */
    fun sameIgnoringBuildTiming(a: DeckDocument, b: DeckDocument): Boolean {
        if (a === b) return true
        if (a.slides.size != b.slides.size) return false
        for (i in a.slides.indices) {
            if (!sameIgnoringBuildTiming(a.slides[i], b.slides[i])) return false
        }
        return a.copy(slides = emptyList()) == b.copy(slides = emptyList())
    }

    /** Whether [a] and [b] differ at most in the times that start their builds. */
    fun sameIgnoringBuildTiming(a: SlideSpec?, b: SlideSpec?): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        if (a.beats.size != b.beats.size || a.nodes.size != b.nodes.size) return false
        for (i in a.beats.indices) {
            if (a.beats[i] != b.beats[i] && a.beats[i].withoutTiming() != b.beats[i].withoutTiming()) return false
        }
        for (i in a.nodes.indices) {
            if (!sameIgnoringBuildTiming(a.nodes[i], b.nodes[i])) return false
        }
        // A reprise's simulation source holds its hub's builds. The chrome never reads it.
        return a.copy(nodes = emptyList(), beats = emptyList(), transition = a.transition?.withoutTiming(), simulation = null) ==
            b.copy(nodes = emptyList(), beats = emptyList(), transition = b.transition?.withoutTiming(), simulation = null)
    }

    /** Whether [a] and [b] differ at most in their builds' delays, here and in their children. */
    fun sameIgnoringBuildTiming(a: NodeSpec, b: NodeSpec): Boolean {
        if (a === b) return true
        if (a.builds.size != b.builds.size) return false
        for (i in a.builds.indices) {
            val x = a.builds[i]
            val y = b.builds[i]
            if (x != y && x.withDelayMs(y.delayMs) != y) return false
        }
        val aChildren = a.children
        val bChildren = b.children
        if (aChildren.size != bChildren.size) return false
        for (i in aChildren.indices) {
            if (!sameIgnoringBuildTiming(aChildren[i], bChildren[i])) return false
        }
        // The builds and children are equivalent: compare the rest of the node.
        return a.copy(builds = b.builds).withChildren(bChildren) == b
    }

    /** The beat without the values that only time its builds: stagger, phases and auto-advance. */
    private fun BeatSpec.withoutTiming(): BeatSpec = copy(stagger = null, phases = null, autoAdvanceMs = null)

    /** The transition without the values that only time it: its delay, stagger and phases. */
    private fun TransitionSpec.withoutTiming(): TransitionSpec = copy(delayMs = null, stagger = null, phases = null)

    private fun Build.withDelayMs(delayMs: Int?): Build = when (this) {
        is Build.Enter -> copy(delayMs = delayMs)
        is Build.Exit -> copy(delayMs = delayMs)
        is Build.Emphasis -> copy(delayMs = delayMs)
        is Build.Change -> copy(delayMs = delayMs)
        is Build.Sim -> copy(delayMs = delayMs)
        is Build.Playback -> this
    }
}

/** Keeps a document while only its build timing changes; see [BuildTimingEquivalence]. */
object DocumentBuildTimingPolicy : SnapshotMutationPolicy<DeckDocument> {
    override fun equivalent(a: DeckDocument, b: DeckDocument): Boolean = BuildTimingEquivalence.sameIgnoringBuildTiming(a, b)
}

/** Keeps a slide while only its build timing changes; see [BuildTimingEquivalence]. */
object SlideBuildTimingPolicy : SnapshotMutationPolicy<SlideSpec?> {
    override fun equivalent(a: SlideSpec?, b: SlideSpec?): Boolean = BuildTimingEquivalence.sameIgnoringBuildTiming(a, b)
}
