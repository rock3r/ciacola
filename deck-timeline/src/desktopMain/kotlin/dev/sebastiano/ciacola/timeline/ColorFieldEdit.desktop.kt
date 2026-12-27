@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.shortcut

/**
 * The text of a colour field in the Animate inspector. Text the author typed is saved once: on
 * Enter, or when the field loses focus, also because the selection moved.
 * Until the author types, the field follows the document, also while it has focus, so an undo is
 * never written back when the focus leaves.
 */
internal class ColorFieldEdit(
    val textState: TextFieldState,
    private val shown: State<String>,
    private val isCurrent: State<() -> Boolean>,
    private val onSave: State<(String) -> String?>,
) {
    /** The last text that this class put in the field or saved. Any other text was typed. */
    private var settled by mutableStateOf(shown.value)

    var isFocused: Boolean by mutableStateOf(false)
        private set

    val isTyped: Boolean get() = textState.text.toString() != settled

    private fun show(text: String) {
        settled = text
        if (textState.text.toString() != text) textState.setTextAndPlaceCursorAtEnd(text)
    }

    /** Saves typed text; text that is not a colour, or whose build changed or is gone, is dropped. */
    fun save() {
        if (!isTyped) return
        val saved = if (isCurrent.value()) onSave.value(textState.text.toString()) else null
        show(saved ?: shown.value)
    }

    /** Puts the document's colour back over typed text. Returns whether there was any. */
    fun revert(): Boolean {
        val typed = isFocused && isTyped
        if (typed) show(shown.value)
        return typed
    }

    fun onFocusChanged(focused: Boolean) {
        val wasFocused = isFocused
        isFocused = focused
        if (wasFocused && !focused) save()
    }

    /** Shows the document's colour, unless the author is typing another one. */
    fun followDocument() {
        if (!isFocused || !isTyped) show(shown.value)
    }
}

/**
 * The [ColorFieldEdit] of a field that shows [shown]. [onSave] writes typed text and returns the
 * text the field then shows, or `null` when it is not a colour. [isCurrent] tells whether the
 * document still holds the build the field was composed for. Wrap the section in `key` with its
 * build, so a new selection gets a field of its own.
 */
@Composable
internal fun rememberColorFieldEdit(shown: String, isCurrent: () -> Boolean, onSave: (String) -> String?): ColorFieldEdit {
    val textState = rememberTextFieldState(initialText = shown)
    val latestShown = rememberUpdatedState(shown)
    val latestIsCurrent = rememberUpdatedState(isCurrent)
    val latestOnSave = rememberUpdatedState(onSave)
    val edit = remember(textState) { ColorFieldEdit(textState, latestShown, latestIsCurrent, latestOnSave) }
    LaunchedEffect(shown, edit.isFocused) { edit.followDocument() }
    return edit
}

/**
 * Esc puts the document's colour back over typed text. With nothing typed, the outer bindings keep Esc,
 * but a held Esc does not go on to them.
 */
internal fun Modifier.revertsTypedColorOnEsc(edit: ColorFieldEdit): Modifier =
    shortcut(StudioActions.Cancel, enabled = edit.isTyped, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) { edit.revert() }

/** Whether the document still holds [build] at [ref], whatever its delay is now. */
internal fun DocumentTimelineController.holdsBuild(ref: DocumentTimelineTrackRef.SlideBuildTrack, build: Build): Boolean {
    val now = DocumentTimelineMutationSupport.findNodeOnSlide(store.document, ref.slideId, ref.nodeId)?.builds?.getOrNull(ref.buildIndex)
    return now != null && now.withDelayMs(build.delayMs) == build
}
