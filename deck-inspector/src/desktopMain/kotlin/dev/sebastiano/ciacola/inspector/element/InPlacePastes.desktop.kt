package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.text.TextRange
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/** How long the in-place editor waits for a paste that is still reading the clipboard. */
internal const val PASTE_WAIT_MS = 2_000L

/** Test seam overriding [PASTE_WAIT_MS] for timeout tests without touching public API/ABI. */
@Volatile
internal var inPlacePasteWaitMs: Long = PASTE_WAIT_MS

/**
 * The pastes of one in-place text session, from the keys to the text.
 *
 * A clipboard can be slow to give its text, for example one shared with another device. Each paste
 * reads it on a background thread ([readContext]), so the UI stays responsive, and puts the text in
 * on the UI thread ([apply]) when the read ends. A paste replaces the range that was selected when it
 * started. Pastes made one after another, with nothing in between, land one after the other.
 *
 * Nothing else changes the session while a paste reads. Every other edit, caret move, history step
 * or format is a settle point: it first waits for the pending pastes to land ([awaitBlocking]), at
 * most [PASTE_WAIT_MS], and only then runs. So the range a paste captured is still the right place
 * when it lands. Text that arrives without a key (an input method, a drop) waits in [runAfterPastes].
 *
 * Leaving the session ([afterPastes]: `Esc`, `⌘⏎`, a blur) waits for pending pastes without holding
 * the UI thread. While it waits, [finishing] is true and the editor drops new input.
 */
internal class InPlacePastes(
    private val scope: CoroutineScope,
    private val read: suspend () -> String?,
    /** Puts [text] in place of [range] and returns where the caret is after it. */
    private val apply: (text: String, range: TextRange) -> Int,
    private val readContext: CoroutineContext = Dispatchers.IO,
) {
    /** A paste: [range] is null when it goes right after the paste before it. */
    private class Pending(val range: TextRange?) {
        lateinit var job: Job
        @Volatile var text: String? = null
    }

    private val pending = ArrayDeque<Pending>()
    private val queued = ArrayDeque<() -> Unit>()

    // Where the last paste landed (the caret after its text), for a paste chained after it.
    private var lastEnd: TextRange? = null

    // The selection the newest pending paste started from.
    private var lastStart: TextRange? = null

    /** True while a way out waits for pending pastes: the editor drops input until it ends. */
    var finishing: Boolean = false
        private set

    /** Whether a paste is still reading the clipboard. */
    val hasPending: Boolean get() = pending.isNotEmpty()

    /** Whether a paste at [selection] can queue after the pending ones: nothing moved the selection since the last paste started. */
    fun chainsAt(selection: TextRange): Boolean = pending.isEmpty() || selection == lastStart

    /** Starts a paste that replaces [selection]. Call [chainsAt] first, and settle when it is false. */
    fun paste(selection: TextRange) {
        if (finishing) return
        val entry = Pending(range = if (pending.isEmpty()) selection else null)
        lastStart = selection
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

    /** Puts in, in order, the text of every paste at the head of the queue whose read has ended; then runs what waited for them. */
    fun applyReady() {
        while (true) {
            val head = pending.firstOrNull() ?: break
            if (!head.job.isCompleted) return
            pending.removeFirst()
            // A chained paste goes where the one before it ended, or where it would have gone if it got no text.
            val range = head.range ?: lastEnd ?: continue
            val text = head.text
            lastEnd = if (text != null) TextRange(apply(text, range)) else range
        }
        lastEnd = null
        lastStart = null
        while (queued.isNotEmpty()) queued.removeFirst().invoke()
    }

    /** Runs [action] once every pending paste has landed (or after [PASTE_WAIT_MS]), on the UI thread; at once without one. */
    fun runAfterPastes(action: () -> Unit) {
        if (pending.isEmpty()) return action()
        queued.addLast(action)
        val waitingFor = pending.toList()
        scope.launch {
            withTimeoutOrNull(inPlacePasteWaitMs) { waitingFor.forEach { it.job.join() } }
            if (waitingFor.any { it in pending }) dropPending()
            applyReady()
        }
    }

    /**
     * Runs [then] after every pending paste has landed, or after [timeoutMs] without the ones still
     * reading, without holding the UI thread. Without a pending paste, it runs [then] at once. A
     * second call while it waits does nothing.
     */
    fun afterPastes(timeoutMs: Long = inPlacePasteWaitMs, then: () -> Unit) {
        applyReady()
        if (pending.isEmpty()) return then()
        if (finishing) return
        finishing = true
        scope.launch {
            withTimeoutOrNull(timeoutMs) { pending.toList().forEach { it.job.join() } }
            dropPending()
            applyReady()
            finishing = false
            then()
        }
    }

    /** Waits on this thread for pending pastes, at most [timeoutMs], and puts them in. The settle point. */
    fun awaitBlocking(timeoutMs: Long = inPlacePasteWaitMs) {
        applyReady()
        if (pending.isEmpty()) return
        runBlocking { withTimeoutOrNull(timeoutMs) { pending.toList().forEach { it.job.join() } } }
        dropPending()
        applyReady()
    }

    /**
     * Gives up the first paste still reading and every paste after it: their text never lands. The
     * ones before it have their text and stay to land.
     */
    private fun dropPending() {
        val first = pending.indexOfFirst { !it.job.isCompleted }
        if (first < 0) return
        while (pending.size > first) pending.removeLast().job.cancel()
    }
}
