package dev.sebastiano.ciacola.studio

import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import javax.management.ObjectName

/**
 * One reading of the clocks that tell where the time of a run of work went: wall time, CPU time of
 * the whole process and of the calling thread, garbage collection and JIT compilation.
 *
 * The gap between wall time and CPU time shows waiting: a thread that waits for frames, or a
 * process that gets less CPU than it asks for because the machine is busy. GC and JIT time show the
 * JVM's own work. A field is `-1` when the platform cannot read it.
 */
internal data class RunClocks(
    val wallNanos: Long,
    val processCpuNanos: Long,
    val threadCpuNanos: Long,
    val gcCount: Long,
    val gcMillis: Long,
    val jitMillis: Long,
) {
    companion object {
        private val threads = ManagementFactory.getThreadMXBean()
        private val gcs = ManagementFactory.getGarbageCollectorMXBeans()
        private val compilation = ManagementFactory.getCompilationMXBean()
        private val threadCpuSupported = runCatching { threads.isCurrentThreadCpuTimeSupported }.getOrDefault(false)
        private val jitSupported = compilation?.isCompilationTimeMonitoringSupported == true
        private val processCpu: () -> Long = processCpuReader()

        /** Reads every clock now. The thread CPU time is the calling thread's. */
        fun read(): RunClocks = RunClocks(
            wallNanos = System.nanoTime(),
            processCpuNanos = processCpu(),
            threadCpuNanos = if (threadCpuSupported) threads.currentThreadCpuTime else -1L,
            gcCount = gcs.sumOf { it.collectionCount.coerceAtLeast(0L) },
            gcMillis = gcs.sumOf { it.collectionTime.coerceAtLeast(0L) },
            jitMillis = if (jitSupported) compilation.totalCompilationTime else -1L,
        )

        /**
         * The CPU time of the whole process, GC and JIT threads included. The packaged runtime has no
         * `jdk.management` module, so on Linux this falls back to `/proc/self/stat`, which counts in
         * 10 ms ticks. Elsewhere, without the module, it is not available.
         */
        private fun processCpuReader(): () -> Long {
            val viaBean = runCatching {
                val server = ManagementFactory.getPlatformMBeanServer()
                val name = ObjectName(ManagementFactory.OPERATING_SYSTEM_MXBEAN_NAME)
                (server.getAttribute(name, "ProcessCpuTime") as Number).toLong()
                val reader: () -> Long = {
                    runCatching { (server.getAttribute(name, "ProcessCpuTime") as Number).toLong() }.getOrDefault(-1L)
                }
                reader
            }.getOrNull()
            if (viaBean != null) return viaBean
            val stat = Path.of("/proc/self/stat")
            if (runCatching { procStatCpuNanos(Files.readString(stat)) }.getOrNull() != null) {
                return { runCatching { procStatCpuNanos(Files.readString(stat)) }.getOrNull() ?: -1L }
            }
            return { -1L }
        }
    }
}

/** Nanoseconds per Linux clock tick (USER_HZ), which is 100 on every common kernel. */
private const val PROC_TICK_NANOS = 10_000_000L

/**
 * User plus system CPU time from the text of `/proc/self/stat`, or `null` when it does not parse.
 * The command name in field 2 can hold spaces, so the fields are counted after its closing bracket.
 */
internal fun procStatCpuNanos(stat: String): Long? {
    val fields = stat.substringAfterLast(')').trim().split(' ')
    // After the command name, field 3 (state) is index 0, so utime (14) and stime (15) are 11 and 12.
    val user = fields.getOrNull(11)?.toLongOrNull() ?: return null
    val system = fields.getOrNull(12)?.toLongOrNull() ?: return null
    return (user + system) * PROC_TICK_NANOS
}

/** What happened between two [RunClocks] readings, in milliseconds. A field is `-1` when unknown. */
internal data class RunCost(
    val wallMs: Long,
    val processCpuMs: Long,
    val threadCpuMs: Long,
    val gcCount: Long,
    val gcMs: Long,
    val jitMs: Long,
) {
    /** "wall 152516 ms, process CPU 210000 ms (1.4 cores), UI thread CPU 98000 ms (64%), GC 120 / 3400 ms, JIT 45000 ms" */
    fun format(threadName: String = "UI thread"): String = buildString {
        append("wall ").append(wallMs).append(" ms")
        if (processCpuMs >= 0) {
            append(", process CPU ").append(processCpuMs).append(" ms")
            if (wallMs > 0) append(String.format(Locale.ROOT, " (%.2f cores)", processCpuMs.toDouble() / wallMs))
        }
        if (threadCpuMs >= 0) {
            append(", ").append(threadName).append(" CPU ").append(threadCpuMs).append(" ms")
            if (wallMs > 0) append(" (").append(threadCpuMs * 100 / wallMs).append("%)")
        }
        append(", GC ").append(gcCount).append(" collections ").append(gcMs).append(" ms")
        if (jitMs >= 0) append(", JIT ").append(jitMs).append(" ms")
    }

    companion object {
        fun between(start: RunClocks, end: RunClocks): RunCost {
            fun delta(a: Long, b: Long) = if (a < 0 || b < 0) -1L else (b - a).coerceAtLeast(0L)
            return RunCost(
                wallMs = (end.wallNanos - start.wallNanos) / 1_000_000L,
                processCpuMs = delta(start.processCpuNanos, end.processCpuNanos).let { if (it < 0) -1 else it / 1_000_000L },
                threadCpuMs = delta(start.threadCpuNanos, end.threadCpuNanos).let { if (it < 0) -1 else it / 1_000_000L },
                gcCount = delta(start.gcCount, end.gcCount),
                gcMs = delta(start.gcMillis, end.gcMillis),
                jitMs = delta(start.jitMillis, end.jitMillis),
            )
        }
    }
}

/** The machine the run is on: processors, heap and collectors. Logged once per timed phase. */
internal fun runMachineSummary(): String {
    val runtime = Runtime.getRuntime()
    val gcNames = ManagementFactory.getGarbageCollectorMXBeans().joinToString("+") { it.name }
    return "${runtime.availableProcessors()} processors, max heap ${runtime.maxMemory() / (1024 * 1024)} MB, $gcNames"
}

/**
 * Keeps the [capacity] slowest items seen so far, by [cost]. Adding is cheap enough to call once
 * per warm-up unit; nothing is formatted until [slowest].
 */
internal class SlowestItems<T>(private val capacity: Int, private val cost: (T) -> Long) {
    private val items = ArrayList<T>(capacity + 1)

    fun add(item: T) {
        if (items.size < capacity) {
            items += item
            return
        }
        val minIndex = items.indices.minBy { cost(items[it]) }
        if (cost(item) > cost(items[minIndex])) items[minIndex] = item
    }

    /** The kept items, slowest first. */
    fun slowest(): List<T> = items.sortedByDescending(cost)
}
