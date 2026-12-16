package dev.sebastiano.ciacola.studio.warmup

import dev.sebastiano.ciacola.studio.RunClocks
import dev.sebastiano.ciacola.studio.RunCost
import dev.sebastiano.ciacola.studio.SlowestItems
import dev.sebastiano.ciacola.studio.runMachineSummary
import org.slf4j.Logger

/** How many of the slowest warm-up units the timing summary names. */
internal const val WARM_UP_SLOWEST_UNITS_LOGGED = 8

/**
 * Where the time of one warm-up pass went: wall time, CPU time of the process and of the UI thread,
 * GC and JIT, plus the slowest units. Call [beginUnit] and [endUnit] on the UI thread around each
 * unit, then [log] once when the pass ends. It logs two lines, and only scene and beat numbers, never
 * slide content.
 */
internal class WarmUpTiming {
    /** Frames the warm-up waited for in this pass. */
    var frames: Int = 0

    private val start: RunClocks = RunClocks.read()
    private var unitStart: RunClocks = start
    private var unitFrames = 0
    private val slowest = SlowestItems<UnitTiming>(WARM_UP_SLOWEST_UNITS_LOGGED) { it.activeMs }

    fun beginUnit() {
        unitStart = RunClocks.read()
        unitFrames = frames
    }

    /** Records [unit], drawn (or held part-way) after [activeNanos] of active work. */
    fun endUnit(unit: WarmUpUnit, activeNanos: Long) {
        val cost = RunCost.between(unitStart, RunClocks.read())
        slowest.add(UnitTiming(unit, activeNanos / 1_000_000L, cost, frames - unitFrames))
    }

    fun log(logger: Logger, renderApi: String) {
        val cost = RunCost.between(start, RunClocks.read())
        val meanFrame = if (frames > 0) cost.wallMs / frames else 0L
        logger.info(
            "Presentation warm-up timing: {}, {} frames ({} ms each on average); {}, render API {}",
            cost.format(),
            frames,
            meanFrame,
            runMachineSummary(),
            renderApi,
        )
        logger.info(
            "Presentation warm-up slowest units: {}",
            slowest.slowest().joinToString("; ") { it.format() },
        )
    }

    private class UnitTiming(val unit: WarmUpUnit, val activeMs: Long, val cost: RunCost, val frames: Int) {
        fun format(): String = buildString {
            append("segment ").append(unit.segment)
            append(" (scene ").append(unit.fromSceneIndex + 1).append(" beat ").append(unit.fromFrameIndex)
            append(" to scene ").append(unit.toSceneIndex + 1).append(" beat ").append(unit.toFrameIndex).append(")")
            append(" active ").append(activeMs).append(" ms, ").append(frames).append(" frames")
            if (cost.threadCpuMs >= 0) append(", UI thread CPU ").append(cost.threadCpuMs).append(" ms")
            if (cost.processCpuMs >= 0) append(", process CPU ").append(cost.processCpuMs).append(" ms")
            if (cost.gcCount > 0) append(", GC ").append(cost.gcCount).append("/").append(cost.gcMs).append(" ms")
        }
    }
}
