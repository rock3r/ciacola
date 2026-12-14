package dev.sebastiano.ciacola.inspector.sync

import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher

/**
 * A one-thread dispatcher that runs nothing while it is held. A job started on it stays queued until
 * [release], so a test can change the UI before the job runs. It starts held when [startHeld] is
 * true; [hold] holds it again later.
 */
internal class GatedDispatcher(startHeld: Boolean = true) : AutoCloseable {
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()

    @Volatile
    private var gate: CountDownLatch? = null

    val dispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()

    init {
        if (startHeld) hold()
    }

    /** Queues a task that blocks the thread, so everything dispatched after it waits for [release]. */
    fun hold() {
        val latch = CountDownLatch(1)
        gate = latch
        executor.execute { latch.await() }
    }

    fun release() {
        gate?.countDown()
    }

    override fun close() {
        release()
        executor.shutdown()
    }
}
