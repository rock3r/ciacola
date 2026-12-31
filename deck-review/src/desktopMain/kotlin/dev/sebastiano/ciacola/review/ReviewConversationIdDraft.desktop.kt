package dev.sebastiano.ciacola.review

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember

/** A Conversation ID that the author [typed] in the Review panel but did not save, while [savedId] was the saved one. */
internal class UnsavedConversationId(val typed: String, val savedId: String)

/** The ID that the author typed before the panel closed. An ID that was saved after that is the newer one, so it wins. */
internal fun SlideReviewWindow.typedConversationId(): String? =
    unsavedConversationId?.takeIf { it.savedId == store.config.conversationId }?.typed

/**
 * The text of the panel's Conversation ID field. It follows the saved ID. The panel leaves the composition when it
 * closes, so an ID that is not saved yet waits in [window] until the panel opens again.
 */
@Composable
internal fun rememberConversationIdField(window: SlideReviewWindow): TextFieldState {
    val store = window.store
    val field = rememberTextFieldState(initialText = window.typedConversationId() ?: store.effectiveConversationId())
    val followedId = remember { mutableStateOf(store.config.conversationId) }
    LaunchedEffect(store.config.conversationId) {
        val savedId = store.config.conversationId
        // The field already opened with this one, or with what the author typed over it.
        if (savedId == followedId.value) return@LaunchedEffect
        followedId.value = savedId
        val current = store.effectiveConversationId()
        if (current != field.text.toString()) field.setTextAndPlaceCursorAtEnd(current)
    }
    DisposableEffect(window) {
        onDispose {
            val typed = field.text.toString()
            val isUnsaved = typed.isNotBlank() && typed.trim() != store.effectiveConversationId()
            window.unsavedConversationId =
                if (isUnsaved) UnsavedConversationId(typed, store.config.conversationId) else null
        }
    }
    return field
}

/**
 * The text of the Conversation ID field in the comment composer. The composer leaves the composition when it closes,
 * so an ID that is not saved yet waits in [window] until the next composer opens. When an ID is known by then, the
 * composer hides the field and does not use its text, so the typed one is dropped.
 */
@Composable
internal fun rememberComposerConversationIdField(window: SlideReviewWindow): TextFieldState {
    val field = rememberTextFieldState(initialText = window.unsavedComposerConversationId)
    fun keep(typed: String) {
        window.unsavedComposerConversationId = if (window.store.effectiveConversationId().isBlank()) typed else ""
    }
    // While the author types too: after a rebuild of the deck, the new composer can open before the old one is gone.
    val typed = field.text.toString()
    SideEffect { keep(typed) }
    DisposableEffect(window) { onDispose { keep(field.text.toString()) } }
    return field
}
