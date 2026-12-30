package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Typed text that Studio holds outside the document for a while: a field that saves when it loses
 * focus or is disposed, or a draft saved after typing pauses. Quitting, closing the window, switching
 * or opening a deck, Review, Present and "Ask Agent…" do none of those first. So every such field registers its
 * flush here with [RegisterPendingTextEdit], and those flows call [flushAll] before they save or move on.
 *
 * Moving to another slide or element needs no call: the fields are keyed by what they edit, so the
 * move disposes them, and they save on dispose.
 *
 * Once a leave has flushed the fields, it may still wait (for the file to save, or for the author
 * to answer an unsaved-changes prompt), and nothing flushes again. So while [isLeaving] is `true`,
 * every registered field is read-only: [RegisterPendingTextEdit] returns it for the field to use.
 * When the leave is cancelled, [isLeaving] turns `false` and the fields can be edited again.
 *
 * Undo and Redo from the App Bar or the Edit menu act on such a field as `⌘Z` / `Ctrl+Z` and
 * `⇧⌘Z` / `Ctrl+Shift+Z` in the field do. Undo calls [revertTyping]: a focused field with typed text
 * puts its text back, and the document is not stepped. Redo calls [flushAll] first, so the typed text
 * is saved before the redo, as leaving the field would save it.
 *
 * The deck can refuse a save while the field goes away: during a drag, or when the deck became read-only.
 * The field then hands its text over with [keepRefused]. It is saved when the deck takes edits again
 * ([saveRefused]), and the field takes it back when it is shown again before that ([takeBackRefused]).
 * Text whose slide or Build Step is gone from the deck is handed over too, and may never be saved.
 */
@Stable
class PendingTextEdits {
    private class Entry(val flush: () -> Unit, val revert: () -> Boolean, val refusedText: () -> String?, val inOpenGesture: Boolean)

    private class Refused(val place: Any, val deck: Any, val text: String, val save: () -> Boolean)

    private val entries = LinkedHashSet<Entry>()
    private val refused = mutableStateListOf<Refused>()

    /** Whether text of a field that is gone waits for the deck to take edits again. */
    val hasRefused: Boolean
        get() = refused.isNotEmpty()

    /**
     * Keeps [text], which [deck] refused or has no place for any more, for the field at [place]. [save] saves it
     * and returns whether that is done with.
     */
    fun keepRefused(place: Any, deck: Any, text: String, save: () -> Boolean) {
        takeBackRefused(place)
        refused += Refused(place, deck, text, save)
    }

    /**
     * The typed text that is lost if Studio leaves [deck] now: the text kept with [keepRefused], and the text
     * that open fields could not save. Call [flushAll] first, so that only refused text is left. A field of
     * the deck before can hand its text over after the switch, and that text is not part of the answer.
     */
    fun textRefusedBy(deck: Any): List<String> =
        refused.filter { it.deck === deck }.map { it.text } + entries.mapNotNull { it.refusedText() }

    /** The place of kept text that [isHere] finds, or `null`. A place can move or go away while its text is kept. */
    fun refusedPlace(isHere: (place: Any) -> Boolean): Any? = refused.firstOrNull { isHere(it.place) }?.place

    /** The text kept for the field at [place], or `null`. */
    fun refusedText(place: Any): String? = refused.firstOrNull { it.place == place }?.text

    /** The field at [place] shows its text again and saves it itself. */
    fun takeBackRefused(place: Any) {
        refused.removeAll { it.place == place }
    }

    /** Saves the text kept with [keepRefused]. What the deck still refuses is kept. */
    fun saveRefused() {
        for (edit in refused.toList()) if (edit.save()) refused.remove(edit)
    }

    /** Forgets the text kept for a deck that is not open any more. */
    fun dropRefused() = refused.clear()

    /**
     * Whether a leave (quitting, closing the window, switching or opening a deck) is in progress.
     * The window sets it to the same check that stops the Presenter's notes from being edited. It
     * reads Compose state, so a field that reads [isLeaving] updates when the leave starts or ends.
     */
    var leavingProvider: () -> Boolean by mutableStateOf<() -> Boolean>({ false })

    /** Whether registered fields must not take typed text now (see [leavingProvider]). */
    val isLeaving: Boolean
        get() = leavingProvider()

    /** How many fields are registered now. */
    val size: Int
        get() = entries.size

    /**
     * Registers [flush], and [revert] for [revertTyping]; call the returned function to unregister them.
     * [revert] puts back the field's text when the field has focus and holds typed text that is not
     * saved, and returns whether it did. [refusedText] returns the text that [flush] could not save, for
     * [textRefusedBy], or `null`. [inOpenGesture] is for a popover whose edits are one open gesture: see
     * [flushOpenGestures].
     */
    fun register(
        flush: () -> Unit,
        revert: () -> Boolean = { false },
        refusedText: () -> String? = { null },
        inOpenGesture: Boolean = false,
    ): () -> Unit {
        val entry = Entry(flush, revert, refusedText, inOpenGesture)
        entries += entry
        return { entries -= entry }
    }

    /**
     * Saves the fields registered with `inOpenGesture`: a popover, such as a theme colour's, that keeps one gesture
     * open and commits it in its flush. Its edits are finished, unlike a drag, so call this before a flow that
     * cancels open gestures.
     */
    fun flushOpenGestures() {
        for (entry in entries.toList()) if (entry.inOpenGesture) entry.flush()
    }

    /** Saves the text kept with [keepRefused] and every registered field's pending text now, in registration order. */
    fun flushAll() {
        saveRefused()
        for (entry in entries.toList()) entry.flush()
    }

    /**
     * Puts back the text of the focused field that holds typed text not saved yet, as the field's own
     * Undo does. Returns `true` when a field did, so the caller does not also undo the document.
     */
    fun revertTyping(): Boolean {
        var reverted = false
        for (entry in entries.toList()) reverted = entry.revert() || reverted
        return reverted
    }
}

/** The [PendingTextEdits] of the Studio window; `null` where nothing leaves (previews, tests). */
val LocalPendingTextEdits = staticCompositionLocalOf<PendingTextEdits?> { null }

/**
 * Registers [flush], [revert] and [refusedText] with [LocalPendingTextEdits] while this call is in the composition
 * (see [PendingTextEdits.register]). Returns whether a leave is in progress; the field must then be
 * read-only (see [PendingTextEdits.isLeaving]).
 */
@Composable
fun RegisterPendingTextEdit(
    flush: () -> Unit,
    revert: () -> Boolean = { false },
    refusedText: () -> String? = { null },
    inOpenGesture: Boolean = false,
): Boolean {
    val registry = LocalPendingTextEdits.current ?: return false
    val latestFlush by rememberUpdatedState(flush)
    val latestRevert by rememberUpdatedState(revert)
    val latestRefusedText by rememberUpdatedState(refusedText)
    DisposableEffect(registry, inOpenGesture) {
        val unregister = registry.register({ latestFlush() }, { latestRevert() }, { latestRefusedText() }, inOpenGesture)
        onDispose { unregister() }
    }
    return registry.isLeaving
}
