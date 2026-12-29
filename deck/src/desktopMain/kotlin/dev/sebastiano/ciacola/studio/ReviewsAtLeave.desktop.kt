package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.awaitSendsOfClosedStores
import dev.sebastiano.ciacola.review.markUnfinishedSends
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("dev.sebastiano.ciacola.SafeExit")

/**
 * What Studio still has to write besides the deck when it leaves it. The user can still edit the deck, and can
 * still stay, while this runs. So it must not close anything.
 */
internal interface LeaveRest {
    /** Waits until everything is written or the time is up. All calls for one leave share that time. */
    suspend fun write()

    /** Records what [write] did not finish. Call it when Studio is about to leave. */
    suspend fun giveUp()

    companion object {
        val None: LeaveRest = object : LeaveRest {
            override suspend fun write() = Unit
            override suspend fun giveUp() = Unit
        }
    }
}

/**
 * Waits for the comments of [store], and for the sends of the decks that were open before. The store stays open, so
 * it takes comments when the user stays. It closes when Studio goes away. Use a new instance for each leave.
 */
internal class ReviewsAtLeave(private val store: ReviewCommentStore, private val timeoutMs: Long = 1_500L) : LeaveRest {
    private var remainingMs = timeoutMs
    private var isWritten = false

    override suspend fun write() {
        val startNanos = System.nanoTime()
        isWritten = withTimeoutOrNull(remainingMs) {
            store.awaitIdle()
            awaitSendsOfClosedStores()
        } != null
        remainingMs = (remainingMs - (System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)
        if (!isWritten) log.warn("Review comments were still being written after {} ms", timeoutMs)
    }

    /** Marks a send that still runs as failed, because nobody records how it ends. */
    override suspend fun giveUp() {
        if (!isWritten) store.markUnfinishedSends()
    }
}
