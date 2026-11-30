package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.LocalAwtWindow
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import java.awt.Window
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.beans.PropertyChangeListener
import javax.swing.RootPaneContainer

/**
 * Gives the keyboard to the native window of a focusable popup as it opens, so typing reaches a text
 * field inside [content] without a click first.
 *
 * Studio renders Jewel popups in their own native dialogs (`JewelFlags.useCustomPopupRenderer`). Jewel
 * shows a popup's dialog without activating it and only lets it take focus a moment later, so the
 * owner window keeps the keyboard. Compose focus inside the popup still moves, so a focused field
 * draws a caret while every key goes to the owner window until the user clicks the popup.
 *
 * Jewel also hands the popup its owner's composition locals, including the owner's `WindowInfo`: once
 * the popup window has the keyboard, text fields inside it would think their window is unfocused and
 * hide the caret. [content] gets a `WindowInfo` whose window focus follows the popup window instead.
 *
 * Wrap the content of a focusable popup with this. [onFirstFocus] runs once, when the popup window
 * first gains focus, to put Compose focus where typing should land. With Compose's own in-window
 * popups there is no popup window and this only shows [content].
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun FocusPopupWindowOnOpen(onFirstFocus: () -> Unit, content: @Composable () -> Unit) {
    // Jewel hands the popup its owner's composition locals, so these belong to the window the popup
    // opens from.
    val ownerWindow = LocalAwtWindow.current
    val ownerWindowInfo = LocalWindowInfo.current
    val currentOnFirstFocus by rememberUpdatedState(onFirstFocus)
    val popupWindowInfo = remember(ownerWindowInfo) { PopupWindowInfo(ownerWindowInfo) }

    DisposableEffect(ownerWindow, popupWindowInfo) {
        val popupWindow = ownerWindow?.let(::newestFocusablePopupWindow) ?: return@DisposableEffect onDispose {}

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
 * The native window of the focusable popup that [ownerWindow] opened last, or null when it shows none.
 *
 * Jewel shows a popup's window before composing the popup's content, so from inside that content the
 * window is already showing, and it is the newest one. Jewel marks the window focusable only for
 * focusable popups, which keeps tooltips and other non-focusable popups out.
 */
internal fun newestFocusablePopupWindow(ownerWindow: Window): Window? =
    ownerWindow.ownedWindows.lastOrNull { it.isShowing && it.isFocusable }

private const val FOCUSABLE_WINDOW_STATE = "focusableWindowState"
