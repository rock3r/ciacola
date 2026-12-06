package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager

/**
 * Keeps Compose's touch selection handles away from the text fields in [content].
 *
 * Compose Multiplatform 1.13 starts every `BasicTextField(state)` with touch handles armed. It
 * disarms them on the first pointer event over the field, or when the field gains focus while the
 * input mode is not [InputMode.Touch]. On desktop, every mouse button press switches the window to
 * [InputMode.Touch]. So a field that code focuses after a click (a popup that opens on a click, then
 * asks its field for focus) keeps the handles armed until the pointer touches it. A selection made
 * before that, for example with ⌘A or ⇧ and the arrow keys, shows two touch handles, and they draw
 * in the wrong place when the field is in a native popup window (#435).
 *
 * Inside [content], the text fields read the input mode as [InputMode.Keyboard], so gaining focus
 * disarms the handles. Requests to change the input mode still go to the window. Wrap only text
 * fields: other components also read the input mode.
 */
@Composable
fun NoTouchSelectionHandles(content: @Composable () -> Unit) {
    val windowInputModeManager = LocalInputModeManager.current
    val keyboardInputModeManager = remember(windowInputModeManager) {
        KeyboardInputModeManager(windowInputModeManager)
    }
    CompositionLocalProvider(LocalInputModeManager provides keyboardInputModeManager, content = content)
}

private class KeyboardInputModeManager(private val window: InputModeManager) : InputModeManager {
    override val inputMode: InputMode
        get() = InputMode.Keyboard

    override fun requestInputMode(inputMode: InputMode): Boolean = window.requestInputMode(inputMode)
}
