package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.TrackPlan

/**
 * Chooses the one piece-level text state a node shows when several of its builds on one step
 * deliver by word, character or keyboard (for example an enter chained to an exit).
 *
 * The text has a single build state, so a build that has not started must not replace one that is
 * playing. The build that started last wins: it is either the active one or, between builds, the
 * last one that finished. Before any of them starts, the one that starts first wins. A build
 * without a planned track counts as started at 0 ms.
 */
internal class TextBuildStatePick(private val timeMs: Float) {
    var state: DocumentTextRenderState.Build? = null
        private set
    private var startMs = 0
    private var started = false

    fun offer(candidate: DocumentTextRenderState.Build, track: TrackPlan?) {
        val candidateStart = track?.startMs ?: 0
        val candidateStarted = timeMs >= candidateStart
        val wins = state == null || when {
            candidateStarted != started -> candidateStarted
            candidateStarted -> candidateStart >= startMs
            else -> candidateStart < startMs
        }
        if (!wins) return
        state = candidate
        startMs = candidateStart
        started = candidateStarted
    }
}
