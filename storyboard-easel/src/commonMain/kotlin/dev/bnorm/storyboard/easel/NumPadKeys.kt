// Ciacola addition: one place that says which numpad key stands for which main-keyboard key.
package dev.bnorm.storyboard.easel

import androidx.compose.ui.input.key.Key

/**
 * Numpad keys and the main-keyboard key each one stands for. The numpad arrows, Home, End, Page Up,
 * Page Down, Insert and Delete are what the digit keys send with Num Lock off.
 */
private val NumPadToMainKeyboard: Map<Key, Key> = mapOf(
    Key.NumPadEnter to Key.Enter,
    Key.NumPad0 to Key.Zero,
    Key.NumPad1 to Key.One,
    Key.NumPad2 to Key.Two,
    Key.NumPad3 to Key.Three,
    Key.NumPad4 to Key.Four,
    Key.NumPad5 to Key.Five,
    Key.NumPad6 to Key.Six,
    Key.NumPad7 to Key.Seven,
    Key.NumPad8 to Key.Eight,
    Key.NumPad9 to Key.Nine,
    Key.NumPadAdd to Key.Plus,
    Key.NumPadSubtract to Key.Minus,
    Key.NumPadMultiply to Key.Multiply,
    Key.NumPadDivide to Key.Slash,
    Key.NumPadDot to Key.Period,
    Key.NumPadComma to Key.Comma,
    Key.NumPadEquals to Key.Equals,
    Key.NumPadDirectionUp to Key.DirectionUp,
    Key.NumPadDirectionDown to Key.DirectionDown,
    Key.NumPadDirectionLeft to Key.DirectionLeft,
    Key.NumPadDirectionRight to Key.DirectionRight,
    Key.NumPadMoveHome to Key.MoveHome,
    Key.NumPadMoveEnd to Key.MoveEnd,
    Key.NumPadPageUp to Key.PageUp,
    Key.NumPadPageDown to Key.PageDown,
    Key.NumPadInsert to Key.Insert,
    Key.NumPadDelete to Key.Delete,
)

private val MainKeyboardToNumPad: Map<Key, Key> = NumPadToMainKeyboard.entries.associate { (numPad, main) -> main to numPad }

/**
 * The main-keyboard key this numpad key stands for (numpad Enter is Enter, numpad `5` is `5`,
 * numpad `+` is `+`), or this key itself when it is not a numpad key. Raw key handlers compare
 * this instead of [androidx.compose.ui.input.key.KeyEvent.key], so the numpad works like the main keys.
 */
fun Key.toMainKeyboardKey(): Key = NumPadToMainKeyboard[this] ?: this

/** The numpad key that stands for this main-keyboard key, or `null` when the numpad has none. */
fun Key.toNumPadKey(): Key? = MainKeyboardToNumPad[this]

/** Whether this is Enter on the main keyboard or on the numpad. */
fun Key.isEnterKey(): Boolean = toMainKeyboardKey() == Key.Enter
