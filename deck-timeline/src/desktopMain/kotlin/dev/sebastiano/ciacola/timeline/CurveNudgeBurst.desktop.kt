package dev.sebastiano.ciacola.timeline

import kotlin.math.abs

/**
 * Joins quick arrow presses on a curve handle into one undo step, with the rule of the stage and of motion
 * path points: presses on the same handle no more than [NUDGE_BURST_GAP_MS] apart are one burst.
 */
internal class CurveNudgeBurst {
    private var target: Any? = null
    private var lastAtMs = 0L
    private var key = Any()

    /** The merge key of a press on [target]: the key of the press before it when both are in one burst. */
    fun keyFor(target: Any, nowMs: Long = System.currentTimeMillis()): Any {
        if (target != this.target || abs(nowMs - lastAtMs) > NUDGE_BURST_GAP_MS) key = Any()
        this.target = target
        lastAtMs = nowMs
        return key
    }
}
