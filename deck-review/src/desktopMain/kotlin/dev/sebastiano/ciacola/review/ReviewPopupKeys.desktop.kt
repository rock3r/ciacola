package dev.sebastiano.ciacola.review

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import dev.bnorm.storyboard.easel.toMainKeyboardKey

/** The keys that step the slide from the slide surface (`onStoryNavigation`), and Tab, which moves focus. */
private val KeysOwnedByReviewPopup = setOf(
    Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown,
    Key.PageUp, Key.PageDown, Key.Enter, Key.Spacebar, Key.Backspace, Key.Tab,
)

/**
 * Whether [event] belongs to an open review popup (the composer or a pin's popup), although it arrived in
 * the Story window under it.
 *
 * The popup's window takes the keyboard a moment after it shows, so a key pressed right after it opens can
 * still arrive in the Story window. Studio's bindings are off by then, and the slide surface would step the
 * slide on it, or Tab would move focus in this window. Never in front of an audience: there the keys present.
 */
internal fun ReviewStageCoordinator.reviewPopupOwnsKey(event: KeyEvent): Boolean =
    event.type == KeyEventType.KeyDown && event.key.toMainKeyboardKey() in KeysOwnedByReviewPopup &&
        !isAudiencePresentingProvider()
