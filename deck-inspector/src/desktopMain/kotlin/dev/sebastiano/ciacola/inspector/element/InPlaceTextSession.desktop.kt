package dev.sebastiano.ciacola.inspector.element

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import dev.sebastiano.ciacola.document.TextFormat
import dev.sebastiano.ciacola.document.TextFormatToggle
import dev.sebastiano.ciacola.document.TextRangeEdit
import dev.sebastiano.ciacola.document.TextRoleBase

/**
 * One format edit made while editing text on the stage: [format] on `[start, end)` of [text], the
 * session's text after its first [afterEdits] recorded edits. [role] is what the block inherits from
 * its theme role, so bold and italic toggle against the weight and slant that are really drawn.
 * A deck mark toggle has [mark] instead of a [format].
 */
data class InlineFormatStep(
    val afterEdits: Int,
    val text: String,
    val start: Int,
    val end: Int,
    val format: TextFormat?,
    val role: TextRoleBase,
    val mark: InlineMarkToggle? = null,
)

/** A deck mark of [style] turned on or off over a step's range: see [StageTextMarks]. */
data class InlineMarkToggle(val style: String, val on: Boolean)

/**
 * The working copy of an in-place text session (#162): the text edits and format edits made so far,
 * in order, and the session's own undo history.
 *
 * Typing is undone in bursts, as in Keynote: a burst ends when the caret jumps, after a pause, when
 * typing switches to deleting or back, at a new line, a tab or a format edit. A new line, a tab and a
 * paste are steps of their own. Each format edit is its own step. `⌘Z` / `Ctrl+Z` steps back through this
 * history while the session is open, and the same steps become separate document undo steps when it ends ([history]).
 *
 * A format toggle, colour, size or font at a collapsed caret changes nothing yet: it sets a pending
 * typing style, and the next text typed at that caret gets it, as in Keynote. A text style is for the
 * whole block, so it is recorded even when the text is empty.
 */
internal class InPlaceTextSession(private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 }) {

    /**
     * The whole session just before an input method began composing: the text, the selection, the
     * edits and formats, both undo stacks, the pending typing style and the typing burst. [rollBack]
     * puts all of it back, so a composition that is thrown away leaves no trace. [composed] is set
     * once an edit is made while the composition is open.
     */
    class Checkpoint internal constructor(
        val text: String,
        val selection: TextRange,
        internal val edits: Int,
        internal val formats: Int,
        internal val undo: List<Snapshot>,
        internal val redo: List<Snapshot>,
        internal val pending: Map<TextFormatToggle, Boolean>,
        internal val pendingValues: Map<Class<out TextFormat>, TextFormat>,
        internal val pendingCaret: Int,
        internal val typingCaret: Int,
        internal val typingDeletes: Boolean,
        internal val typingAtMs: Long,
    ) {
        var composed: Boolean = false
            internal set
    }

    /** The session's state at one point of its history: what undo and redo put back. */
    data class Snapshot(
        val text: String,
        val selection: TextRange,
        val edits: List<TextRangeEdit>,
        val formats: List<InlineFormatStep>,
    )

    private val recordedEdits = ArrayList<TextRangeEdit>()
    private val formatSteps = ArrayList<InlineFormatStep>()
    private val undoStack = ArrayDeque<Snapshot>()
    private val redoStack = ArrayDeque<Snapshot>()
    private val pending = LinkedHashMap<TextFormatToggle, Boolean>()
    private val pendingValues = LinkedHashMap<Class<out TextFormat>, TextFormat>()
    private var pendingCaret = -1
    private var typingCaret = -1
    private var typingDeletes = false
    private var typingAtMs = 0L

    /** Every text edit recorded so far, as UTF-16 ranges of the text at that moment. */
    val edits: List<TextRangeEdit> get() = recordedEdits

    /** Every format edit so far, in order with [edits]. */
    val formats: List<InlineFormatStep> get() = formatSteps

    /** Changes with every recorded edit, format, undo and redo, so the stage preview follows format-only changes. */
    var version: Int by mutableIntStateOf(0)
        private set

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    /** The pending typing style for [toggle] at [caret], or `null` when typing there keeps the text's own style. */
    fun pendingAt(toggle: TextFormatToggle, caret: Int): Boolean? = if (caret == pendingCaret) pending[toggle] else null

    /** The pending colour, size or font of [kind] at [caret], or `null` when typing there keeps the text's own. */
    fun pendingValueAt(kind: Class<out TextFormat>, caret: Int): TextFormat? = if (caret == pendingCaret) pendingValues[kind] else null

    /**
     * Records the [changes] one input made, from [textBefore] (with [selectionBefore]) to [textAfter].
     * A pending typing style becomes a format edit on the text typed at its caret. A paste [isOwnStep]:
     * undo takes it back without the text typed around it.
     */
    fun recordInput(
        changes: List<TextRangeEdit>,
        textBefore: String,
        selectionBefore: TextRange,
        textAfter: String,
        isOwnStep: Boolean = false,
        role: () -> TextRoleBase,
    ) {
        val real = changes.filter { it.removedLength > 0 || it.insertedText.isNotEmpty() }
        if (real.isEmpty()) return
        val now = clockMs()
        val first = real.first()
        val ownStep = isOwnStep || real.any { '\n' in it.insertedText || it.insertedText == "\t" }
        val deletes = first.insertedText.isEmpty()
        val continues = !ownStep && typingCaret >= 0 && now - typingAtMs <= BURST_GAP_MS && real.size == 1 && deletes == typingDeletes &&
            (first.start == typingCaret || (deletes && first.start + first.removedLength == typingCaret))
        if (!continues) push(undoStack, Snapshot(textBefore, selectionBefore, recordedEdits.toList(), formatSteps.toList()))
        redoStack.clear()
        recordedEdits += real
        val last = real.last()
        // A new line or a tab is a step of its own: the text typed after it starts the next burst.
        typingCaret = if (ownStep) -1 else last.start + last.insertedText.length
        typingAtMs = now
        typingDeletes = deletes
        if (pending.isNotEmpty() || pendingValues.isNotEmpty()) {
            val typed = real.singleOrNull()?.takeIf { it.start == pendingCaret && it.insertedText.isNotEmpty() }
            if (typed != null) {
                val base = role()
                val end = typed.start + typed.insertedText.length
                // Bold goes last: the font and italic decide whether the text can be bold.
                val toggles = pending.entries.sortedBy { it.key == TextFormatToggle.Bold }.map { (toggle, on) -> toggle.format(on) }
                for (format in pendingValues.values + toggles) {
                    formatSteps += InlineFormatStep(recordedEdits.size, textAfter, typed.start, end, format, base)
                }
            }
            clearPending()
        }
        version++
    }

    /** Records [format] on `[start, end)` of [text] as its own undo step. */
    fun format(text: String, selection: TextRange, start: Int, end: Int, format: TextFormat, role: TextRoleBase) {
        // A text style is for the whole block: it is kept even when the block has no text yet.
        if (start == end && format !is TextFormat.Style) return
        push(undoStack, Snapshot(text, selection, recordedEdits.toList(), formatSteps.toList()))
        redoStack.clear()
        formatSteps += InlineFormatStep(recordedEdits.size, text, start, end, format, role)
        endBurst()
        version++
    }

    /** The session as it is now, with [text] and [selection]: see [Checkpoint]. */
    fun checkpoint(text: String, selection: TextRange): Checkpoint = Checkpoint(
        text, selection, recordedEdits.size, formatSteps.size, undoStack.toList(), redoStack.toList(),
        pending.toMap(), pendingValues.toMap(), pendingCaret, typingCaret, typingDeletes, typingAtMs,
    )

    /** The input edits recorded since [checkpoint], in order. */
    fun editsSince(checkpoint: Checkpoint): List<TextRangeEdit> = recordedEdits.drop(checkpoint.edits)

    /** Marks [checkpoint] as the start of a composition that has had at least one edit. */
    fun markComposed(checkpoint: Checkpoint) {
        checkpoint.composed = true
    }

    /**
     * Puts the session back as it was at [checkpoint]. Only input edits and the formats they carry
     * can follow a checkpoint, so its edits and formats are a prefix of the current ones.
     */
    fun rollBack(checkpoint: Checkpoint) {
        while (recordedEdits.size > checkpoint.edits) recordedEdits.removeAt(recordedEdits.lastIndex)
        while (formatSteps.size > checkpoint.formats) formatSteps.removeAt(formatSteps.lastIndex)
        undoStack.clear()
        undoStack.addAll(checkpoint.undo)
        redoStack.clear()
        redoStack.addAll(checkpoint.redo)
        pending.clear()
        pending.putAll(checkpoint.pending)
        pendingValues.clear()
        pendingValues.putAll(checkpoint.pendingValues)
        pendingCaret = checkpoint.pendingCaret
        typingCaret = checkpoint.typingCaret
        typingDeletes = checkpoint.typingDeletes
        typingAtMs = checkpoint.typingAtMs
        version++
    }

    /** Forgets every edit, format and history step: the session starts again on another text. */
    fun clear() {
        recordedEdits.clear()
        formatSteps.clear()
        undoStack.clear()
        redoStack.clear()
        clearPending()
        endBurst()
        version++
    }

    /**
     * Records turning the [style] mark on or off ([on]) over `[start, end)` of [text] as its own undo
     * step. An empty range stands for the whole text.
     */
    fun mark(text: String, selection: TextRange, start: Int, end: Int, style: String, on: Boolean, role: TextRoleBase) {
        push(undoStack, Snapshot(text, selection, recordedEdits.toList(), formatSteps.toList()))
        redoStack.clear()
        formatSteps += InlineFormatStep(recordedEdits.size, text, start, end, null, role, InlineMarkToggle(style, on))
        endBurst()
        version++
    }

    /**
     * Flips the pending typing style for [toggle] at [caret]. [applied] says whether the text there
     * already has it; a pending style equal to it is dropped.
     */
    fun togglePending(toggle: TextFormatToggle, caret: Int, applied: Boolean) {
        movePendingTo(caret)
        val on = !(pending[toggle] ?: applied)
        if (on == applied) pending.remove(toggle) else pending[toggle] = on
        endBurst()
        version++ // The toolbar shows the pending style.
    }

    /** Sets a pending colour, size or font ([format]) at [caret]: the next text typed there gets it. */
    fun setPending(format: TextFormat, caret: Int) {
        movePendingTo(caret)
        pendingValues[format.javaClass] = format
        endBurst()
        version++ // The toolbar shows the pending value.
    }

    private fun movePendingTo(caret: Int) {
        if (caret != pendingCaret) {
            clearPending()
            pendingCaret = caret
        }
    }

    private fun clearPending() {
        pending.clear()
        pendingValues.clear()
        pendingCaret = -1
    }

    /**
     * The session's states on the current line of its history, oldest first, ending with the state
     * now ([currentText] and every edit and format so far). Each state after the first is one undo step.
     */
    fun history(currentText: String): List<Snapshot> =
        undoStack.toList() + Snapshot(currentText, TextRange.Zero, recordedEdits.toList(), formatSteps.toList())

    /** Steps back one burst or format edit. Returns the state to restore, or `null` when there is none. */
    fun undo(text: String, selection: TextRange): Snapshot? = step(from = undoStack, to = redoStack, text, selection)

    /** Steps forward again after [undo]. */
    fun redo(text: String, selection: TextRange): Snapshot? = step(from = redoStack, to = undoStack, text, selection)

    private fun step(from: ArrayDeque<Snapshot>, to: ArrayDeque<Snapshot>, text: String, selection: TextRange): Snapshot? {
        val target = from.removeLastOrNull() ?: return null
        push(to, Snapshot(text, selection, recordedEdits.toList(), formatSteps.toList()))
        recordedEdits.clear()
        recordedEdits += target.edits
        formatSteps.clear()
        formatSteps += target.formats
        clearPending()
        endBurst()
        version++
        return target
    }

    private fun endBurst() {
        typingCaret = -1
    }

    private fun push(stack: ArrayDeque<Snapshot>, snapshot: Snapshot) {
        stack.addLast(snapshot)
        if (stack.size > MAX_STEPS) stack.removeFirst()
    }

    private companion object {
        /** A pause longer than this starts a new typing burst. */
        const val BURST_GAP_MS = 1_000L
        const val MAX_STEPS = 200
    }
}
