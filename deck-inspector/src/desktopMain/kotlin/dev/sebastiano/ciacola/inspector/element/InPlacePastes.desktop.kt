package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.text.TextRange
import dev.sebastiano.ciacola.document.TextRangeEdit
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
 * A paste replaces the range that was selected when it started, not the selection when its read
 * ends: the field drops its selection on a blur. The editor reports each edit to the text
 * ([remap]), so the range follows the text typed meanwhile. A paste made while another one is still
 * reading goes right after the text of that one, as it would if the first had landed at once.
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
    private val apply: (text: String, range: TextRange) -> Unit,
    private val readContext: CoroutineContext = Dispatchers.IO,
) {
    private class Pending(var range: TextRange, val chained: Boolean) {
        lateinit var job: Job
        @Volatile var text: String? = null
    }

    private val pending = ArrayDeque<Pending>()

    /** True while a way out waits for pending pastes: the editor ignores input until it ends. */
    var finishing: Boolean = false
        private set

    /** Whether a paste is still reading the clipboard. */
    val hasPending: Boolean get() = pending.isNotEmpty()

    /** Starts a paste that replaces [selection], the selection now. */
    fun paste(selection: TextRange) {
        if (finishing) return
        // After a paste still reading, this one goes where that one's text ends.
        val entry = pending.lastOrNull()?.let { Pending(TextRange(it.range.max), chained = true) } ?: Pending(selection, chained = false)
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
            val text = head.text
            if (text != null) {
                apply(text, head.range)
            } else {
                // Nothing landed: the paste chained after this one takes its range.
                pending.firstOrNull()?.takeIf { it.chained }?.range = head.range
            }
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

    /** Moves the range of every pending paste through [edits], made to the text in this order. */
    fun remap(edits: List<TextRangeEdit>) {
        for (entry in pending) {
            var range = entry.range
            for (edit in edits) range = range.through(edit)
            entry.range = range
        }
    }

    /** Keeps every pending range inside a text of [length] characters, after the whole text changed (an undo). */
    fun clampTo(length: Int) {
        for (entry in pending) entry.range = TextRange(entry.range.start.coerceIn(0, length), entry.range.end.coerceIn(0, length))
    }

    /** Gives up the pastes that are still reading: their text never lands. */
    private fun dropPending() {
        pending.forEach { it.job.cancel() }
        pending.clear()
    }
}

/**
 * This range after [edit]. Text inserted at the range's start or end stays outside it. A range
 * inside removed text collapses where the inserted text ends.
 */
internal fun TextRange.through(edit: TextRangeEdit): TextRange {
    val removedEnd = edit.start + edit.removedLength
    val delta = edit.insertedText.length - edit.removedLength
    fun start(p: Int) = when {
        p < edit.start -> p
        p >= removedEnd -> p + delta
        else -> edit.start + edit.insertedText.length
    }
    fun end(p: Int) = when {
        p <= edit.start -> p
        p >= removedEnd -> p + delta
        else -> edit.start + edit.insertedText.length
    }
    val a = start(min)
    val b = maxOf(a, end(max))
    return TextRange(a, b)
}
