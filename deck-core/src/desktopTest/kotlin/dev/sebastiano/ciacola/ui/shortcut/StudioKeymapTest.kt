@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.ui.shortcut

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyShortcut
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StudioKeymapTest {
    private val linux = StudioKeymap(isMac = false)
    private val mac = StudioKeymap(isMac = true)

    @Test
    fun modeChordsUseCtrlOnLinuxAndCmdOnMac() {
        assertEquals(KeyShortcut(Key.R, ctrl = true, shift = true), linux.keyShortcut(StudioActions.ReviewMode))
        assertEquals(KeyShortcut(Key.R, meta = true, shift = true), mac.keyShortcut(StudioActions.ReviewMode))
        assertEquals(KeyShortcut(Key.E, ctrl = true, shift = true), linux.keyShortcut(StudioActions.EditMode))
        assertEquals(KeyShortcut(Key.P, ctrl = true, shift = true), linux.keyShortcut(StudioActions.PresentMode))
    }

    @Test
    fun noLinuxBindingUsesMetaAndNoMacPrimaryBindingUsesCtrl() {
        for (definition in linux.definitions()) {
            for (sequence in definition.defaultShortcuts) {
                assertFalse(sequence.first.meta, "${definition.action.title} binds Super on Linux")
            }
        }
        for (definition in mac.definitions()) {
            for (sequence in definition.defaultShortcuts) {
                assertFalse(sequence.first.ctrl, "${definition.action.title} binds Control on macOS")
            }
        }
    }

    @Test
    fun menuShortcutsComeFromTheKeymapBindings() {
        assertEquals(KeyShortcut(Key.F9), linux.keyShortcut(StudioActions.Timeline))
        assertEquals(KeyShortcut(Key.F7), linux.keyShortcut(StudioActions.DeckTheme))
        assertEquals(KeyShortcut(Key.F8), linux.keyShortcut(StudioActions.Issues))
        assertEquals(KeyShortcut(Key.Z, ctrl = true), linux.keyShortcut(StudioActions.Undo))
        assertEquals(KeyShortcut(Key.Z, ctrl = true, shift = true), linux.keyShortcut(StudioActions.Redo))
        assertEquals(KeyShortcut(Key.P, ctrl = true, alt = true), linux.keyShortcut(StudioActions.Fullscreen))
        assertEquals(KeyShortcut(Key.G, meta = true), mac.keyShortcut(StudioActions.JumpToSlide))
        assertEquals(KeyShortcut(Key.Three, ctrl = true, alt = true), linux.keyShortcut(StudioActions.SwitchToDeck[2]))
        assertNull(linux.keyShortcut(StudioActions.Inspector))
    }

    @Test
    fun f5AndShiftF5StartPresentingWhileTheMenuKeepsItsChord() {
        for (keymap in listOf(linux, mac)) {
            for (shift in listOf(false, true)) {
                val f5 = JewelKeySequence(JewelKeyStroke(Key.F5, shift = shift))
                assertEquals(listOf(StudioActions.PresentMode.id), keymap.keymap.actionIdsFor(f5), "F5 shift=$shift")
            }
        }
        assertEquals(KeyShortcut(Key.P, ctrl = true, shift = true), linux.keyShortcut(StudioActions.PresentMode))
    }

    @Test
    fun ctrlYRedoIsLinuxAndWindowsOnly() {
        val ctrlY = JewelKeySequence(JewelKeyStroke(Key.Y, ctrl = true))
        assertEquals(listOf(StudioActions.Redo.id), linux.keymap.actionIdsFor(ctrlY))
        assertTrue(mac.keymap.actionIdsFor(JewelKeySequence(JewelKeyStroke(Key.Y, meta = true))).isEmpty())
    }

    @Test
    fun everyBindingResolvesToExactlyOneAction() {
        for (keymap in listOf(linux, mac)) {
            for (definition in keymap.definitions()) {
                for (sequence in definition.defaultShortcuts) {
                    assertEquals(
                        listOf(definition.action.id),
                        keymap.keymap.actionIdsFor(sequence),
                        "${sequence.displayText()} conflicts",
                    )
                }
            }
        }
    }

    @Test
    fun commandGateDropsTheOtherRoutesEchoOfOneKeyPress() {
        var now = 0L
        val gate = StudioCommandGate(windowNanos = 100, clock = { now })
        var runs = 0
        val id = StudioActions.Timeline.id

        assertTrue(gate.run(id, StudioCommandGate.Origin.Keyboard) { runs++ })
        now = 10
        assertFalse(gate.run(id, StudioCommandGate.Origin.Menu) { runs++ }, "accelerator echo of the same press")
        assertEquals(1, runs)

        now = 20
        assertTrue(gate.run(id, StudioCommandGate.Origin.Keyboard) { runs++ }, "a second press runs")
        now = 25
        assertTrue(gate.run(id, StudioCommandGate.Origin.Keyboard) { runs++ }, "same-route repeats always run")
        gate.onKeyReleased()
        now = 30
        assertTrue(gate.run(id, StudioCommandGate.Origin.Menu) { runs++ }, "a menu click after the key is released runs")
        now = 500
        assertTrue(gate.run(id, StudioCommandGate.Origin.Menu) { runs++ }, "a later menu click runs")
        now = 510
        assertFalse(gate.run(id, StudioCommandGate.Origin.Keyboard) { runs++ }, "key echo of a menu accelerator")
        now = 700
        assertTrue(gate.run(id, StudioCommandGate.Origin.Keyboard) { runs++ }, "a later key press runs")
        assertEquals(6, runs)
    }
}
