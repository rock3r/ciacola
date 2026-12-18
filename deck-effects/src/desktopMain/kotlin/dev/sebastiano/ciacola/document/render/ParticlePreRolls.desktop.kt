package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import dev.sebastiano.ciacola.sim.ParticleSimulation
import dev.sebastiano.ciacola.sim.SimConfig
import dev.sebastiano.ciacola.sim.SimPreRoll
import dev.sebastiano.ciacola.sim.SimSchedule
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

internal actual fun requestParticlePreRoll(
    key: Any?,
    config: SimConfig,
    schedule: SimSchedule,
    preRollTick: Long,
): ParticlePreRollTask = ParticlePreRolls.request(key, config, schedule, preRollTick)

internal actual fun keepParticlePreRoll(key: Any, preRoll: SimPreRoll) = ParticlePreRolls.keep(key, preRoll)

internal actual fun findParticlePreRoll(key: Any?, schedule: SimSchedule, preRollTick: Long): ParticlePreRollTask? =
    ParticlePreRolls.find(key, schedule, preRollTick)

internal actual fun noteParticlePreRoll(systemId: String, source: ParticlePreRollSource) =
    ParticlePreRollStats.record(systemId) { it.copy(ready = it.ready + (source to (it.ready[source] ?: 0) + 1)) }

internal actual fun noteParticlePreRollFramesSkipped(systemId: String, frames: Int, waitedMs: Long) {
    // Only the node id: never slide text.
    CiacolaLoggers.Effects.debug(
        "Particle system {} drew {} frames without particles ({} ms) while its pre-warm ran in the background",
        systemId,
        frames,
        waitedMs,
    )
    ParticlePreRollStats.record(systemId) { it.copy(framesSkipped = it.framesSkipped + frames) }
}

/**
 * Counts, per particle system (node id), how its pre-roll became ready and how many live frames it
 * skipped while waiting for one. Read by tests and diagnostics; [reset] starts a new count.
 */
object ParticlePreRollStats {
    /** One system's counts. */
    data class Counts(val ready: Map<ParticlePreRollSource, Int> = emptyMap(), val framesSkipped: Int = 0) {
        fun readyFrom(source: ParticlePreRollSource): Int = ready[source] ?: 0
    }

    private val counts = HashMap<String, Counts>()

    @Synchronized
    internal fun record(systemId: String, change: (Counts) -> Counts) {
        counts[systemId] = change(counts[systemId] ?: Counts())
    }

    /** The counts since the last [reset]. */
    @Synchronized
    fun snapshot(): Map<String, Counts> = counts.toMap()

    @Synchronized
    fun reset() = counts.clear()

    /** Background pre-rolls queued or running now. */
    val pendingBackground: Int get() = ParticlePreRolls.pending
}

/**
 * Computes particle pre-rolls on one low-priority background thread, newest request first (the
 * system on screen usually asked last), and keeps the last [MAX_KEPT] keyed results.
 */
internal object ParticlePreRolls {
    private const val MAX_KEPT = 8

    private val order = AtomicLong()

    private val kept = object : LinkedHashMap<Any, Task>(MAX_KEPT, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Any, Task>): Boolean = size > MAX_KEPT
    }

    private val executor = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS,
        // Executed tasks are always Tasks, so the queue can order them.
        @Suppress("UNCHECKED_CAST")
        (PriorityBlockingQueue<Task>() as PriorityBlockingQueue<Runnable>),
    ) { runnable ->
        Executors.defaultThreadFactory().newThread(runnable).apply {
            name = "ciacola-particle-pre-roll"
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }

    @Synchronized
    fun find(key: Any?, schedule: SimSchedule, preRollTick: Long): Task? =
        key?.let { kept[it] }?.takeIf { !it.failed && it.schedule.agreesBefore(schedule, preRollTick) }

    /** `true` when the work finished without a result. */
    private val Task.failed: Boolean get() = isDone && result == null

    @Synchronized
    fun request(key: Any?, config: SimConfig, schedule: SimSchedule, preRollTick: Long): Task {
        find(key, schedule, preRollTick)?.let { return it }
        val task = Task(config, schedule, order.incrementAndGet())
        if (key != null) kept[key] = task
        executor.execute(task)
        return task
    }

    /** Background pre-rolls queued or running now. */
    val pending: Int get() = executor.queue.size + executor.activeCount

    @Synchronized
    fun keep(key: Any, preRoll: SimPreRoll) {
        if (find(key, preRoll.schedule, preRoll.tick)?.isDone == true) return
        kept[key] = Task(null, preRoll.schedule, order.incrementAndGet()).also { it.finish(preRoll) }
    }

    class Task(
        private val config: SimConfig?,
        override val schedule: SimSchedule,
        private val sequence: Long,
    ) : ParticlePreRollTask, Runnable, Comparable<Task> {
        private val finished = CountDownLatch(1)

        @Volatile
        override var result: SimPreRoll? = null
            private set

        override val isDone: Boolean get() = finished.count == 0L

        override fun await(timeoutMs: Long): Boolean = timeoutMs > 0 && finished.await(timeoutMs, TimeUnit.MILLISECONDS) || isDone

        fun finish(preRoll: SimPreRoll) {
            result = preRoll
            finished.countDown()
        }

        override fun run() {
            // Without a result (an exception), the UI thread simulates the pre-roll itself, as it did
            // before, and sees the error there.
            try {
                result = ParticleSimulation.computePreRoll(checkNotNull(config), schedule)
            } finally {
                finished.countDown()
            }
        }

        // Newest first.
        override fun compareTo(other: Task): Int = other.sequence.compareTo(sequence)
    }
}
