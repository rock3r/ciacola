package dev.sebastiano.ciacola.inspector.element

import kotlin.math.abs

/** Arrow-key nudges closer together than this are one burst, and one undo step. */
internal const val ELEMENT_NUDGE_BURST_GAP_MS = 1_000L

/** Tells which arrow-key nudges of the stage selection belong together, so a burst of presses is one undo step. */
internal class NudgeBurst {
    private data class Key(val target: NodeEditTarget?, val burst: Int)

    private var last: Key? = null
    private var ended = false
    private var lastAtMs = 0L

    /**
     * The merge key of a nudge of [target] at [nowMs]: the key of the nudge before it when that one moved
     * the same elements on the same build a moment ago, or a new one. The store also starts a new step when
     * another edit came between.
     */
    fun mergeKey(target: NodeEditTarget?, nowMs: Long): Any {
        val previous = last
        val sameBurst = !ended && previous != null && previous.target == target && abs(nowMs - lastAtMs) <= ELEMENT_NUDGE_BURST_GAP_MS
        val key = if (sameBurst) previous else Key(target, (previous?.burst ?: 0) + 1)
        last = key
        ended = false
        lastAtMs = nowMs
        return key
    }

    /** The next nudge starts a new step, even when the author comes back to the same elements at once. */
    fun end() {
        ended = true
    }
}
