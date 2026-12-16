package dev.sebastiano.ciacola.inspector.element

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/** How long leaving the in-place editor waits for a paste that is still reading the clipboard. */
internal const val PASTE_WAIT_MS = 2_000L

/**
 * The pastes of one in-place text session, from the keys to the text.
 *
 * A clipboard can be slow to give its text, for example one shared with another device. Each paste
 * reads it on a background thread ([readContext]), so the UI stays responsive, and puts the text in
 * on the UI thread ([apply]) when the read ends. Pastes land in the order they were made.
 *
 * Leaving the session must not lose a paste that is still reading. [afterPastes] runs the way out
 * (`Esc`, `⌘⏎`, a blur) once every pending paste has landed, or after [PASTE_WAIT_MS]. While it
 * waits, [finishing] is true and the editor takes no more input. [awaitBlocking] is for the ways out
 * that cannot wait (a slide change, a mode switch): it holds the UI thread for at most
 * [PASTE_WAIT_MS], and only while a paste is still reading.
 */
internal class InPlacePastes(
    private val scope: CoroutineScope,
    private val read: suspend () -> String?,
    private val apply: (String) -> Unit,
    private val readContext: CoroutineContext = Dispatchers.IO,
) {
    private class Pending {
        lateinit var job: Job
        @Volatile var text: String? = null
    }

    private val pending = ArrayDeque<Pending>()

    /** True while a way out waits for pending pastes: the editor ignores input until it ends. */
    var finishing: Boolean = false
        private set

    /** Whether a paste is still reading the clipboard. */
    val hasPending: Boolean get() = pending.isNotEmpty()

    /** Starts a paste. Its text lands at the selection as it is when the read ends. */
    fun paste() {
        if (finishing) return
        val entry = Pending()
        entry.job = scope.launch(readContext) {
            entry.text = try {
                read()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null // A clipboard that fails to give its text pastes nothing, as the field's own paste does.
            }
        }
        pending.addLast(entry)
        scope.launch {
            entry.job.join()
            applyReady()
        }
    }

    /** Puts in, in order, the text of every paste at the head of the queue whose read has ended. */
    fun applyReady() {
        while (true) {
            val head = pending.firstOrNull() ?: return
            if (!head.job.isCompleted) return
            pending.removeFirst()
            head.text?.let(apply)
        }
    }

    /**
     * Runs [then] after every pending paste has landed, or after [timeoutMs] without the ones still
     * reading. Without a pending paste, it runs [then] at once. A second call while it waits does nothing.
     */
    fun afterPastes(timeoutMs: Long = PASTE_WAIT_MS, then: () -> Unit) {
        applyReady()
        if (pending.isEmpty()) return then()
        if (finishing) return
        finishing = true
        scope.launch {
            withTimeoutOrNull(timeoutMs) { pending.toList().forEach { it.job.join() } }
            applyReady()
            dropPending()
            finishing = false
            then()
        }
    }

    /** Waits on this thread for pending pastes, at most [timeoutMs], and puts them in. For ways out that cannot wait. */
    fun awaitBlocking(timeoutMs: Long = PASTE_WAIT_MS) {
        applyReady()
        if (pending.isEmpty()) return
        runBlocking { withTimeoutOrNull(timeoutMs) { pending.toList().forEach { it.job.join() } } }
        applyReady()
        dropPending()
    }

    /** Gives up the pastes that are still reading: their text never lands. */
    private fun dropPending() {
        pending.forEach { it.job.cancel() }
        pending.clear()
    }
}
