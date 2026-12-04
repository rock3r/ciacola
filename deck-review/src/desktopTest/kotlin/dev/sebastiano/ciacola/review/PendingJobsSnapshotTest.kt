package dev.sebastiano.ciacola.review

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertTrue

class PendingJobsSnapshotTest {
    @Test
    fun snapshotOfASetThatAnotherThreadEmptiesNeverThrows() {
        val set = ConcurrentHashMap.newKeySet<Int>()
        val running = AtomicBoolean(true)
        // Keeps the set flipping between one element and none, the state a single pending store job
        // is in while it completes.
        val churn = thread(name = "pending-jobs-churn") {
            while (running.get()) {
                set.add(1)
                set.remove(1)
            }
        }
        try {
            repeat(2_000_000) {
                val copy = snapshotOf(set)
                assertTrue(copy.size <= 1)
            }
        } finally {
            running.set(false)
            churn.join()
        }
    }
}
