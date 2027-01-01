package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import javax.swing.SwingUtilities
import kotlinx.coroutines.delay
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.LocalComponent

/**
 * Puts Compose focus inside a native popup as it opens, so typing reaches a text field inside
 * [content] without a click first.
 *
 * Studio renders Jewel popups in their own native dialogs (`JewelFlags.useCustomPopupRenderer`).
 * Since Jewel 0.43 (JEWEL-1464) those dialogs never take the native keyboard focus: the owner window
 * keeps it, and Jewel routes its key events to the popup that is on top. The popup's content keeps
 * the owner's `WindowInfo`, so a focused text field inside it draws its caret while the owner window
 * is focused.
 *
 * Wrap the content of a focusable popup with this. [onFirstFocus] runs once, when the popup window
 * first shows, to put Compose focus where typing should land. A popup that is drawn inside its owner
 * window, as on Linux with X11, has no window of its own: [onFirstFocus] then runs after the popup's
 * first frame.
 */
@OptIn(ExperimentalJewelApi::class)
@Composable
fun FocusPopupWindowOnOpen(onFirstFocus: () -> Unit, content: @Composable () -> Unit) {
    // Jewel's native popup renderer sets LocalComponent to the popup's own panel. Since Jewel 0.43,
    // LocalAwtWindow inside the popup is the popup's own dialog, so the popup window is the one with an
    // owner. Outside a CiacolaJewelWindow (headless UI tests) nothing provides LocalComponent and
    // reading it throws.
    val popupPanel = if (LocalInCiacolaJewelWindow.current) LocalComponent.current else null
    val currentOnFirstFocus by rememberUpdatedState(onFirstFocus)

    LaunchedEffect(popupPanel) {
        val popupWindow = popupPanel?.let(SwingUtilities::getWindowAncestor)
            ?.takeIf { it.owner != null }
        // Jewel measures the popup before it shows its window: focus only once the window is on screen.
        while (popupWindow?.isShowing == false) delay(FIRST_FOCUS_POLL_MS)
        // The content can take the focus once it has been laid out.
        withFrameNanos {}
        currentOnFirstFocus()
    }

    content()
}

/**
 * True inside a [CiacolaJewelWindow], and so inside the popups it opens, which get their owner's
 * composition locals: there Jewel provides `LocalComponent`.
 */
internal val LocalInCiacolaJewelWindow = staticCompositionLocalOf { false }

private const val FIRST_FOCUS_POLL_MS = 16L
