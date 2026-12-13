package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.LocalAwtWindow
import androidx.compose.ui.awt.awtEventOrNull
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.rememberDialogState
import java.awt.KeyEventDispatcher
import java.awt.KeyboardFocusManager
import java.awt.Rectangle
import java.awt.event.KeyEvent as AwtKeyEvent
import javax.swing.JComponent
import javax.swing.Timer
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.LocalComponent
import org.jetbrains.jewel.foundation.theme.JewelTheme

/**
 * A modal dialog in its own native window, drawn with stock Jewel.
 *
 * The window that composes this dialog owns it. The dialog opens centred over that window, so it
 * shows on the same screen, also when that window is full screen on a second display. It takes the
 * keyboard while it is open and blocks input to its owner. When it closes, the owner gets the
 * keyboard back.
 *
 * A key that is still held down when the dialog closes (the `Enter` that confirmed it, or the `Esc`
 * that cancelled it) does not reach the owner: its repeats are dropped until the key is released.
 * Without this, a held `Esc` would go on through the owner's Escape chain, for example to leave
 * full screen while presenting.
 *
 * The dialog has a shortcut host of its own only if [content] installs one, for example with
 * `StudioPopupShortcutRoot`: the owner window's keymap bindings never see the dialog's keys.
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalJewelApi::class)
@Composable
fun CiacolaDialogWindow(
    title: String,
    size: DpSize,
    onCloseRequest: () -> Unit,
    resizable: Boolean = false,
    content: @Composable () -> Unit,
) {
    val owner = LocalAwtWindow.current
    val isDark = JewelTheme.isDark
    val heldKeys = remember { HeldKeys() }
    val position = remember(owner, size) { dialogPositionOver(owner?.bounds, size) }
    val state = rememberDialogState(position = position, size = size)
    DisposableEffect(heldKeys) {
        onDispose { heldKeys.dropRepeatsUntilReleased() }
    }
    DialogWindow(
        onCloseRequest = onCloseRequest,
        state = state,
        title = title,
        resizable = resizable,
        onPreviewKeyEvent = heldKeys::track,
    ) {
        // Jewel popups opened from the dialog (a text field's context menu) anchor to its own panel.
        val panel = remember(window) {
            window.contentPane.components.filterIsInstance<JComponent>().firstOrNull() ?: window.rootPane
        }
        // A click on the dialog's background keeps the focused field focused, as in other Studio windows.
        SideEffect { window.isClearFocusOnMouseDownEnabled = false }
        CompositionLocalProvider(
            LocalComponent provides panel,
            LocalInCiacolaJewelWindow provides true,
            LocalHostWindowDensity provides LocalDensity.current,
        ) {
            CiacolaJewelTheme(isDark = isDark) {
                ProvideStudioMotion {
                    Box(Modifier.fillMaxSize().background(JewelTheme.globalColors.panelBackground)) {
                        content()
                    }
                }
            }
        }
    }
}

/**
 * Where a dialog of [size] opens: centred over [ownerBounds], and inside them when it fits. With no
 * owner it opens in the middle of the screen.
 */
internal fun dialogPositionOver(ownerBounds: Rectangle?, size: DpSize): WindowPosition {
    if (ownerBounds == null || ownerBounds.width <= 0 || ownerBounds.height <= 0) {
        return WindowPosition(Alignment.Center)
    }
    // AWT window coordinates are in the same user-space units as WindowPosition's dp.
    val width = size.width.value.toInt()
    val height = size.height.value.toInt()
    val x = ownerBounds.x + ((ownerBounds.width - width) / 2).coerceAtLeast(0)
    val y = ownerBounds.y + ((ownerBounds.height - height) / 2).coerceAtLeast(0)
    return WindowPosition(x.dp, y.dp)
}

/**
 * The keys held down in a dialog window. When the dialog closes, [dropRepeatsUntilReleased] keeps the
 * repeats of the keys still down from reaching the window that gets the keyboard back.
 */
internal class HeldKeys {
    private val down = mutableSetOf<Int>()

    /** Records a key going down or up. Never consumes the event. */
    fun track(event: KeyEvent): Boolean {
        val code = event.awtEventOrNull?.keyCode ?: return false
        when (event.type) {
            KeyEventType.KeyDown -> down += code
            KeyEventType.KeyUp -> down -= code
        }
        return false
    }

    fun dropRepeatsUntilReleased() {
        if (down.isEmpty()) return
        HeldKeyRepeatFilter(down.toSet()).install()
        down.clear()
    }
}

/**
 * Drops every event of [keyCodes] in the app until each key is released (its release is dropped
 * too). It also stops when no repeat arrives for [timeoutMs], in case the release went to another
 * application. Each dropped repeat restarts that wait, so a key held for a long time never leaks a
 * repeat into the window behind the dialog.
 */
internal class HeldKeyRepeatFilter(
    keyCodes: Set<Int>,
    private val timeoutMs: Int = 2_000,
) : KeyEventDispatcher {
    private val pending = keyCodes.toMutableSet()
    private var timer: Timer? = null
    private var installed = false

    /** `true` while it still drops some key's events. */
    val isActive: Boolean get() = pending.isNotEmpty()

    fun install() {
        if (installed || pending.isEmpty()) return
        installed = true
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(this)
        timer = Timer(timeoutMs) { uninstall() }.apply {
            isRepeats = false
            start()
        }
    }

    override fun dispatchKeyEvent(e: AwtKeyEvent): Boolean {
        if (pending.isEmpty()) return false
        return when (e.id) {
            AwtKeyEvent.KEY_PRESSED -> {
                if (e.keyCode !in pending) return false
                timer?.restart()
                true
            }

            AwtKeyEvent.KEY_TYPED -> pending.any { typedCharOf(it) == e.keyChar }
            AwtKeyEvent.KEY_RELEASED -> {
                if (e.keyCode !in pending) return false
                pending -= e.keyCode
                if (pending.isEmpty()) uninstall()
                true
            }

            else -> false
        }
    }

    private fun uninstall() {
        pending.clear()
        timer?.stop()
        timer = null
        if (installed) {
            installed = false
            KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(this)
        }
    }

    private fun typedCharOf(keyCode: Int): Char? = when (keyCode) {
        AwtKeyEvent.VK_ENTER -> '\n'
        AwtKeyEvent.VK_ESCAPE -> '\u001b'
        AwtKeyEvent.VK_SPACE -> ' '
        else -> null
    }
}
