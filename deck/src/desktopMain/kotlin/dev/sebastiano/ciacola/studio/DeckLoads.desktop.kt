package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.decks.resolveDeckSource
import dev.sebastiano.ciacola.document.documentOfWorkingFile
import java.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.withContext

/**
 * Loads the decks that the user chooses, for the welcome window and for Studio.
 *
 * A stopped load keeps the lock of its deck file until the disk answers. A second load of the same deck would
 * find that lock and open the deck read-only, so it first waits for the stopped one. A load of another deck
 * never waits.
 *
 * @param scope Runs the loads. It must outlive the Studio window, and it must not be a scope of the application:
 * the application waits for its own work when it quits, and nothing can interrupt a disk that does not answer.
 */
internal class DeckLoads(private val scope: CoroutineScope) {
    private class Load {
        /** The file that this load locks, once it is known. */
        @Volatile
        var file: Path? = null
        var jobs: List<Job> = emptyList()
    }

    /** The loads that can still hold a lock that no open deck owns, the oldest one first. */
    private val unfinished = mutableListOf<Load>()

    /**
     * Opens [deck] with [open], after the earlier loads of the same deck ended. Call it once in a coroutine, and
     * cancel that coroutine before you load another deck. A cancelled call returns at once, also when the disk
     * does not answer. [release] then closes what [open] still returns.
     */
    suspend fun <T> load(deck: DeckEntry, release: (T) -> Unit, open: suspend () -> T): T {
        val load = Load()
        val opened = CompletableDeferred<T>()
        val work = scope.async(start = CoroutineStart.LAZY) {
            // A load that was stopped before this ends takes no lock, so nobody has to wait for it.
            load.file = withContext(Dispatchers.IO) { lockedFileOf(deck) }
            earlierLoadsOfSameFile(load).forEach { it.jobs.joinAll() }
            val result = open()
            if (!opened.complete(result)) release(result)
        }
        // The caller can still close the opened deck after the work ended, so the load ends with both.
        load.jobs = listOf(work, currentCoroutineContext().job)
        synchronized(unfinished) { unfinished += load }
        load.jobs.forEach { job -> job.invokeOnCompletion { forgetIfFinished(load) } }
        work.invokeOnCompletion { error -> if (error != null) opened.completeExceptionally(error) }
        work.start()
        try {
            return opened.await()
        } catch (c: CancellationException) {
            work.cancel()
            // The deck can have opened just before the call was cancelled.
            if (!opened.completeExceptionally(c) && !opened.isCancelled) release(opened.getCompleted())
            throw c
        }
    }

    private fun earlierLoadsOfSameFile(load: Load): List<Load> = synchronized(unfinished) {
        unfinished.takeWhile { it !== load }.filter { it.file != null && it.file == load.file }
    }

    private fun forgetIfFinished(load: Load) {
        synchronized(unfinished) { if (load.jobs.all { it.isCompleted }) unfinished -= load }
    }
}

/**
 * The file that stands for the lock of [deck], or `null` for a deck inside the app. It is the same one for every
 * path to a file, and for a `.ciacola` document and its unpacked deck file. It reads only the disk of [deck].
 */
private fun lockedFileOf(deck: DeckEntry): Path? {
    // When the path is not valid, opening the deck reports it.
    val source = runCatching { resolveDeckSource(deck) }.getOrNull() as? DeckSource.File ?: return null
    val file = realPathOf(source.place)
    return documentOfWorkingFile(file)?.let(::realPathOf) ?: file
}
