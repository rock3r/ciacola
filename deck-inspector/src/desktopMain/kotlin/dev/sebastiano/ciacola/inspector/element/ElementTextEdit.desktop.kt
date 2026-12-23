package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import dev.sebastiano.ciacola.ui.RegisterPendingTextEdit
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus

/**
 * The edit in a text field that holds one element's own value (a code block's source, an image's
 * file), saved when the field is left (#154). Call it inside `key(nodeId)` with a save that writes
 * to that node only, so:
 * - leaving the field saves, once (a guard stops leaving and being disposed from saving twice);
 * - selecting another element disposes the field, which saves the typed text to its own element;
 * - the guard follows the document, so an edit an undo took back can be made again.
 */
@Stable
internal class ElementTextEdit(val state: TextFieldState, private val save: (String) -> Boolean) {
    var focused by mutableStateOf(false)
        internal set

    /**
     * Whether Studio is leaving the deck: the field is read-only, its text already flushed. Set on
     * every composition by [rememberElementTextEdit], which reads the leave state in the caller's scope.
     */
    var readOnly: Boolean = false
        internal set

    /** The last entry [save] refused (not a valid value); cleared by the next edit or the document. */
    var invalid by mutableStateOf(false)
        internal set

    internal var documentText: String = state.text.toString()
    internal var saved: String = documentText

    /** Saves the text unless it is the document's or was already saved; flags it when [save] refuses it. */
    fun commit() {
        val text = state.text.toString()
        if (text == documentText || text == saved) {
            invalid = false
            return
        }
        invalid = !save(text)
        if (!invalid) saved = text
    }

    /**
     * The document now holds [text] (an undo, a reload, another edit). A field with nothing typed
     * since it last matched the document follows it, even while it has the focus. Otherwise leaving
     * the field would write the old text back.
     */
    internal fun documentChanged(text: String) {
        if (text == documentText) return
        val shown = state.text.toString()
        val untouched = shown == documentText || shown == saved
        documentText = text
        saved = text
        if (untouched) {
            if (shown != text) state.setTextAndPlaceCursorAtEnd(text)
            invalid = false
        }
    }

    /** Puts the document's text back. */
    fun revert() {
        state.setTextAndPlaceCursorAtEnd(documentText)
        invalid = false
    }

    /** Undo from the App Bar or a menu while typing here: puts the document's text back, as `⌘Z` in the field does. */
    fun revertTyping(): Boolean {
        val typed = focused && state.text.toString() != documentText
        if (typed) revert()
        return typed
    }
}

/** An [ElementTextEdit] showing [documentText]; [save] returns `false` for text it cannot write. */
@Composable
internal fun rememberElementTextEdit(documentText: String, save: (String) -> Boolean): ElementTextEdit {
    val latestSave by rememberUpdatedState(save)
    val edit = remember { ElementTextEdit(TextFieldState(documentText)) { latestSave(it) } }
    SideEffect { edit.documentChanged(documentText) }
    // Once the author leaves the field, it shows the document's text again.
    LaunchedEffect(documentText, edit.focused) {
        if (!edit.focused && edit.state.text.toString() != documentText) {
            edit.state.setTextAndPlaceCursorAtEnd(documentText)
            edit.invalid = false
        }
    }
    DisposableEffect(edit) { onDispose { edit.commit() } }
    // Quitting or switching decks neither blurs nor disposes the field before the save: it flushes it.
    edit.readOnly = RegisterPendingTextEdit(flush = { edit.commit() }, revert = { edit.revertTyping() })
    return edit
}

/** Tracks focus for a field bound to [edit]: leaving it saves, and the Studio yields its shortcuts while typing. */
internal fun Modifier.elementTextEdit(edit: ElementTextEdit, controller: DocumentElementInspectorController): Modifier =
    onFocusChanged { s ->
        if (edit.focused && !s.hasFocus) edit.commit()
        edit.focused = s.hasFocus
        controller.textInputHasFocus = s.hasFocus
    }.trackAuthoringTextInputFocus()
