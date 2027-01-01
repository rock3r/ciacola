package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.LocalAwtWindow
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.beans.PropertyChangeListener
import javax.swing.RootPaneContainer
import javax.swing.SwingUtilities
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.LocalComponent

/**
 * Gives the keyboard to the native window of a focusable popup as it opens, so typing reaches a text
 * field inside [content] without a click first.
 *
 * Studio renders Jewel popups in their own native dialogs (`JewelFlags.useCustomPopupRenderer`). Jewel
 * shows a popup's dialog without activating it and only lets it take focus a moment later, so the
 * owner window keeps the keyboard. Compose focus inside the popup still moves, so a focused field
 * draws a caret while every key goes to the owner window until the user clicks the popup.
 *
 * Jewel hands the popup its owner's composition locals, including the owner's `WindowInfo`: once
 * the popup window has the keyboard, text fields inside it would think their window is unfocused and
 * hide the caret. [content] gets a `WindowInfo` whose window focus follows the popup window instead.
 *
 * Wrap the content of a focusable popup with this. [onFirstFocus] runs once, when the popup window
 * first gains focus, to put Compose focus where typing should land. A popup that is drawn inside its
 * owner window, as on Linux with X11, has no window of its own: [onFirstFocus] then runs after the
 * popup's first frame.
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalJewelApi::class)
@Composable
fun FocusPopupWindowOnOpen(onFirstFocus: () -> Unit, content: @Composable () -> Unit) {
    // Jewel hands the popup its owner's composition locals, so these belong to the window the popup
    // opens from. LocalComponent is the exception: Jewel's native popup renderer sets it to the popup's
    // own panel. Outside a CiacolaJewelWindow (headless UI tests) nothing provides it and reading it
    // throws.
    val ownerWindow = LocalAwtWindow.current
    val ownerWindowInfo = LocalWindowInfo.current
    val popupPanel = if (LocalInCiacolaJewelWindow.current) LocalComponent.current else null
    val currentOnFirstFocus by rememberUpdatedState(onFirstFocus)
    val popupWindowInfo = remember(ownerWindowInfo) { PopupWindowInfo(ownerWindowInfo) }
    val hasOwnWindow = remember(popupPanel, ownerWindow) {
        popupPanel != null && SwingUtilities.getWindowAncestor(popupPanel).let { it != null && it !== ownerWindow }
    }

    LaunchedEffect(Unit) {
        if (hasOwnWindow) return@LaunchedEffect
        // The content can take the focus once it has been laid out.
        withFrameNanos {}
        currentOnFirstFocus()
    }

    DisposableEffect(popupPanel, ownerWindow, popupWindowInfo) {
        val popupWindow = popupPanel?.let(SwingUtilities::getWindowAncestor)
            ?.takeIf { it !== ownerWindow }
            ?: return@DisposableEffect onDispose {}

        fun focusIfAllowed() {
            if (popupWindow.isShowing && popupWindow.focusableWindowState && !popupWindow.isFocused) {
                val target = (popupWindow as? RootPaneContainer)?.contentPane ?: popupWindow
                target.requestFocus()
            }
        }

        // Jewel turns focusableWindowState back on just after showing the window: from then on it can
        // take the keyboard.
        val stateListener = PropertyChangeListener { event -> if (event.newValue == true) focusIfAllowed() }
        val focusListener = object : WindowAdapter() {
            var focusedBefore = false

            override fun windowGainedFocus(e: WindowEvent) {
                popupWindowInfo.popupWindowFocused = true
                if (!focusedBefore) {
                    focusedBefore = true
                    currentOnFirstFocus()
                }
            }

            override fun windowLostFocus(e: WindowEvent) {
                popupWindowInfo.popupWindowFocused = false
            }
        }
        popupWindowInfo.popupWindowFocused = popupWindow.isFocused
        popupWindow.addPropertyChangeListener(FOCUSABLE_WINDOW_STATE, stateListener)
        popupWindow.addWindowFocusListener(focusListener)
        focusIfAllowed()

        onDispose {
            popupWindow.removePropertyChangeListener(FOCUSABLE_WINDOW_STATE, stateListener)
            popupWindow.removeWindowFocusListener(focusListener)
            popupWindowInfo.popupWindowFocused = null
        }
    }

    CompositionLocalProvider(LocalWindowInfo provides popupWindowInfo, content = content)
}

/** The owner's [WindowInfo], except that window focus is the popup window's once there is one. */
private class PopupWindowInfo(private val ownerWindowInfo: WindowInfo) : WindowInfo by ownerWindowInfo {
    var popupWindowFocused: Boolean? by mutableStateOf(null)

    override val isWindowFocused: Boolean
        get() = popupWindowFocused ?: ownerWindowInfo.isWindowFocused
}

/**
 * True inside a [CiacolaJewelWindow], and so inside the popups it opens, which get their owner's
 * composition locals: there Jewel provides `LocalComponent`.
 */
internal val LocalInCiacolaJewelWindow = staticCompositionLocalOf { false }

private const val FOCUSABLE_WINDOW_STATE = "focusableWindowState"
