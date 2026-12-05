package dev.bnorm.storyboard.easel

import androidx.compose.ui.input.key.Key
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NumPadKeysTest {
    @Test
    fun numPadKeysMapToTheirMainKeyboardKeys() {
        val expected = mapOf(
            Key.NumPadEnter to Key.Enter,
            Key.NumPad0 to Key.Zero,
            Key.NumPad5 to Key.Five,
            Key.NumPad9 to Key.Nine,
            Key.NumPadAdd to Key.Plus,
            Key.NumPadSubtract to Key.Minus,
            Key.NumPadMultiply to Key.Multiply,
            Key.NumPadDivide to Key.Slash,
            Key.NumPadDot to Key.Period,
            Key.NumPadEquals to Key.Equals,
            Key.NumPadDirectionUp to Key.DirectionUp,
            Key.NumPadPageDown to Key.PageDown,
            Key.NumPadDelete to Key.Delete,
        )
        for ((numPad, main) in expected) {
            assertEquals(main, numPad.toMainKeyboardKey(), "$numPad")
            assertEquals(numPad, main.toNumPadKey(), "$main")
        }
    }

    @Test
    fun otherKeysAreLeftAlone() {
        for (key in listOf(Key.Enter, Key.A, Key.Five, Key.Spacebar, Key.Escape, Key.F5)) {
            assertEquals(key, key.toMainKeyboardKey())
        }
        assertNull(Key.A.toNumPadKey())
        assertNull(Key.Spacebar.toNumPadKey())
    }

    @Test
    fun enterAndNumPadEnterAreBothEnter() {
        assertTrue(Key.Enter.isEnterKey())
        assertTrue(Key.NumPadEnter.isEnterKey())
        assertFalse(Key.Spacebar.isEnterKey())
        assertFalse(Key.NumPad5.isEnterKey())
    }
}
