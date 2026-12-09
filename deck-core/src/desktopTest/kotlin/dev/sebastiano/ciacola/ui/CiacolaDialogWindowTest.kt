package dev.sebastiano.ciacola.ui

import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import java.awt.Component
import java.awt.Rectangle
import java.awt.event.KeyEvent
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CiacolaDialogWindowTest {

    @Test
    fun aDialogOpensCentredOverItsOwnerOnTheOwnersScreen() {
        // An owner full screen on a second display, to the right of a 1512-point-wide laptop screen.
        val owner = Rectangle(1512, 0, 1920, 1080)

        val position = dialogPositionOver(owner, DpSize(420.dp, 400.dp))

        assertEquals(WindowPosition((1512 + 750).dp, 340.dp), position)
    }

    @Test
    fun aDialogLargerThanItsOwnerStartsAtTheOwnersCorner() {
        val owner = Rectangle(-1280, 200, 300, 200)

        val position = dialogPositionOver(owner, DpSize(420.dp, 400.dp))

        assertEquals(WindowPosition((-1280).dp, 200.dp), position)
    }

    @Test
    fun aDialogWithoutOwnerOpensInTheMiddleOfTheScreen() {
        assertEquals(WindowPosition(Alignment.Center), dialogPositionOver(null, DpSize(420.dp, 400.dp)))
        assertEquals(WindowPosition(Alignment.Center), dialogPositionOver(Rectangle(), DpSize(420.dp, 400.dp)))
    }

    @Test
    fun theRepeatsOfAHeldKeyAreDroppedUntilItIsReleased() {
        val filter = HeldKeyRepeatFilter(setOf(KeyEvent.VK_ESCAPE))

        assertTrue(filter.dispatchKeyEvent(key(KeyEvent.KEY_PRESSED, KeyEvent.VK_ESCAPE)), "a repeat is dropped")
        assertTrue(filter.dispatchKeyEvent(typed('\u001b')), "the repeat's typed character is dropped")
        assertTrue(filter.dispatchKeyEvent(key(KeyEvent.KEY_PRESSED, KeyEvent.VK_ESCAPE)))
        assertTrue(filter.dispatchKeyEvent(key(KeyEvent.KEY_RELEASED, KeyEvent.VK_ESCAPE)), "the release is dropped")

        assertFalse(filter.isActive, "the filter stops after the release")
        assertFalse(filter.dispatchKeyEvent(key(KeyEvent.KEY_PRESSED, KeyEvent.VK_ESCAPE)), "the next press goes through")
    }

    @Test
    fun otherKeysGoThroughWhileAKeyIsHeld() {
        val filter = HeldKeyRepeatFilter(setOf(KeyEvent.VK_ENTER))

        assertFalse(filter.dispatchKeyEvent(key(KeyEvent.KEY_PRESSED, KeyEvent.VK_RIGHT)))
        assertFalse(filter.dispatchKeyEvent(key(KeyEvent.KEY_RELEASED, KeyEvent.VK_RIGHT)))
        assertFalse(filter.dispatchKeyEvent(typed('a')))
        assertTrue(filter.dispatchKeyEvent(typed('\n')), "Enter's typed character is dropped")
        assertTrue(filter.isActive)
    }

    @Test
    fun eachHeldKeyMustBeReleasedBeforeTheFilterStops() {
        val filter = HeldKeyRepeatFilter(setOf(KeyEvent.VK_ENTER, KeyEvent.VK_SHIFT))

        assertTrue(filter.dispatchKeyEvent(key(KeyEvent.KEY_RELEASED, KeyEvent.VK_SHIFT)))
        assertTrue(filter.isActive)
        assertTrue(filter.dispatchKeyEvent(key(KeyEvent.KEY_PRESSED, KeyEvent.VK_ENTER)))
        assertTrue(filter.dispatchKeyEvent(key(KeyEvent.KEY_RELEASED, KeyEvent.VK_ENTER)))
        assertFalse(filter.isActive)
    }

    @Test
    fun aKeyHeldLongerThanTheTimeoutKeepsItsRepeatsDropped() {
        val filter = HeldKeyRepeatFilter(setOf(KeyEvent.VK_ESCAPE), timeoutMs = 600)
        SwingUtilities.invokeAndWait { filter.install() }
        try {
            // Repeats keep arriving for more than three times the timeout.
            repeat(20) {
                Thread.sleep(100)
                var dropped = false
                SwingUtilities.invokeAndWait { dropped = filter.dispatchKeyEvent(key(KeyEvent.KEY_PRESSED, KeyEvent.VK_ESCAPE)) }
                assertTrue(dropped, "repeat ${it + 1} is dropped")
            }
            var active = false
            SwingUtilities.invokeAndWait { active = filter.isActive }
            assertTrue(active, "the filter is still active while the key repeats")

            // With no repeat for longer than the timeout, the release is assumed lost and the filter stops.
            Thread.sleep(2_000)
            SwingUtilities.invokeAndWait { active = filter.isActive }
            assertFalse(active, "the filter stops when the repeats stop")
        } finally {
            SwingUtilities.invokeAndWait { filter.dispatchKeyEvent(key(KeyEvent.KEY_RELEASED, KeyEvent.VK_ESCAPE)) }
        }
    }

    private val source = object : Component() {}

    private fun key(id: Int, code: Int) =
        KeyEvent(source, id, System.currentTimeMillis(), 0, code, KeyEvent.CHAR_UNDEFINED)

    private fun typed(char: Char) =
        KeyEvent(source, KeyEvent.KEY_TYPED, System.currentTimeMillis(), 0, KeyEvent.VK_UNDEFINED, char)
}
