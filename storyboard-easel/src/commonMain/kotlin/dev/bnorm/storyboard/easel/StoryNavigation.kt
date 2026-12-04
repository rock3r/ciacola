package dev.bnorm.storyboard.easel

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.easel.internal.requestFocus
import kotlinx.coroutines.launch

@Composable
fun Modifier.onStoryNavigation(
    animatic: Animatic,
    isTextInputActive: () -> Boolean = { false },
): Modifier {
    val coroutineScope = rememberCoroutineScope()

    fun handle(event: KeyEvent): Boolean {
        if (isTextInputActive()) return false
        when (event.type) {
            KeyEventType.KeyDown -> {
                when (event.key) {
                    // Presentation clickers send PageDown/PageUp (some send Space/Enter).
                    Key.DirectionRight,
                    Key.DirectionDown,
                    Key.PageDown,
                    Key.Enter,
                    Key.NumPadEnter,
                    Key.Spacebar,
                        -> {
                        coroutineScope.launch {
                            animatic.advance(AdvanceDirection.Forward)
                        }
                        return true
                    }

                    Key.DirectionLeft,
                    Key.DirectionUp,
                    Key.PageUp,
                    Key.Backspace,
                        -> {
                        coroutineScope.launch {
                            animatic.advance(AdvanceDirection.Backward)
                        }
                        return true
                    }
                }
            }
        }

        return false
    }

    return requestFocus().onKeyEvent { handle(it) }
}
