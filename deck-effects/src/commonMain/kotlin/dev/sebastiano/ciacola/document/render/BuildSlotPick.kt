package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.TrackPlan

/**
 * Chooses the one value a node shows in a single-value build slot (its piece-level text state, a
 * child's delivery, its path trim, or its content effect) when several of its builds on one step
 * write that slot, for example an enter chained to an exit.
 *
 * A build that has not started must not replace one that is playing. The build that started last
 * wins: it is either the active one or, between builds, the last one that finished. Before any of
 * them starts, the one that starts first wins. Builds that start together keep list order (the
 * later one wins). A build without a planned track counts as started at 0 ms.
 */
internal class BuildSlotPick<T : Any>(private val timeMs: Float) {
    var value: T? = null
        private set
    private var startMs = 0
    private var started = false

    fun offer(candidate: T, track: TrackPlan?) {
        val candidateStart = track?.startMs ?: 0
        val candidateStarted = timeMs >= candidateStart
        val wins = value == null || when {
            candidateStarted != started -> candidateStarted
            candidateStarted -> candidateStart >= startMs
            else -> candidateStart < startMs
        }
        if (!wins) return
        value = candidate
        startMs = candidateStart
        started = candidateStarted
    }
}

/** One [BuildSlotPick] per key, for slots that hold a value per child (`by: child` deliveries). */
internal class BuildSlotPicks<K : Any, T : Any>(private val timeMs: Float) {
    private val picks = LinkedHashMap<K, BuildSlotPick<T>>()

    fun offer(key: K, candidate: T, track: TrackPlan?) = picks.getOrPut(key) { BuildSlotPick(timeMs) }.offer(candidate, track)

    fun forEach(action: (K, T) -> Unit) = picks.forEach { (key, pick) -> pick.value?.let { action(key, it) } }
}
