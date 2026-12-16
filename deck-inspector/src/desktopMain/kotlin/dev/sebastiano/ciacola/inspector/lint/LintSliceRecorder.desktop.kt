package dev.sebastiano.ciacola.inspector.lint

import java.lang.management.ManagementFactory
import kotlin.math.roundToInt

/**
 * Records the wall time and the CPU time of each UI slice of a full-deck lint.
 *
 * A slice never suspends, so it runs on one thread, and that thread's CPU clock covers the whole
 * slice. Wall time also counts the time the thread waited for a core, which grows with machine
 * load; CPU time does not.
 */
internal class LintSliceRecorder {
    val wallDurationsMs = mutableListOf<Double>()

    /** Empty when the JVM cannot measure thread CPU time. */
    val cpuDurationsMs = mutableListOf<Double>()

    private var startNs = System.nanoTime()
    private var cpuStartNs = currentThreadCpuTimeNs()

    fun elapsedMs(): Double = (System.nanoTime() - startNs) / 1_000_000.0

    /** Records the slice that started at the last [restart], with its [elapsedMs] wall time. */
    fun record(elapsedMs: Double) {
        wallDurationsMs += elapsedMs
        val cpuEndNs = currentThreadCpuTimeNs()
        if (cpuStartNs >= 0L && cpuEndNs >= 0L) {
            cpuDurationsMs += (cpuEndNs - cpuStartNs) / 1_000_000.0
        }
    }

    fun restart() {
        startNs = System.nanoTime()
        cpuStartNs = currentThreadCpuTimeNs()
    }

    private companion object {
        private val threadMxBean = ManagementFactory.getThreadMXBean()

        /** CPU time of the current thread in nanoseconds, or -1 when the JVM cannot measure it. */
        fun currentThreadCpuTimeNs(): Long =
            if (threadMxBean.isCurrentThreadCpuTimeSupported) threadMxBean.currentThreadCpuTime else -1L
    }
}

/** The 95th percentile of [values], or 0 when there are none. */
internal fun p95Of(values: List<Double>): Double {
    if (values.isEmpty()) return 0.0
    val sorted = values.sorted()
    val idx = ((sorted.size - 1) * 0.95).roundToInt().coerceIn(0, sorted.lastIndex)
    return sorted[idx]
}
