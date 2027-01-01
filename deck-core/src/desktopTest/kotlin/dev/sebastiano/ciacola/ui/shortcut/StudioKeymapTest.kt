@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.ui.shortcut

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyShortcut
import java.awt.AWTEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import javax.swing.JPanel
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelActionId
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
        // The one exception: the Resize Panel keys are IntelliJ's Resize Tool Window keys, which are
        // ⌃⌥ and an arrow on macOS too (#200). Control is not the primary modifier there.
        val controlOnMac = setOf(
            StudioActions.ResizePanelLeft, StudioActions.ResizePanelRight, StudioActions.ResizePanelUp,
            StudioActions.ResizePanelDown, StudioActions.ResizePanelToMinimum, StudioActions.ResizePanelToMaximum,
        )
        for (definition in mac.definitions().filterNot { it.action in controlOnMac }) {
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
        assertEquals(KeyShortcut(Key.I, ctrl = true, alt = true), linux.keyShortcut(StudioActions.Inspector))
        assertEquals(KeyShortcut(Key.I, meta = true, alt = true), mac.keyShortcut(StudioActions.Inspector))
    }

    @Test
    fun theMenuKeyOpensContextMenusOnWindowsAndLinux() {
        val menuKey = JewelKeySequence(JewelKeyStroke(Key(KeyEvent.VK_CONTEXT_MENU)))

        assertEquals(listOf(StudioActions.ShowContextMenu.id), linux.keymap.actionIdsFor(menuKey))
        assertEquals(emptyList(), mac.keymap.actionIdsFor(menuKey))
        assertEquals(KeyShortcut(Key.F10, shift = true), linux.keyShortcut(StudioActions.ShowContextMenu))
    }

    @Test
    fun f5AndShiftF5StartPresentingWhileTheMenuKeepsItsChord() {
        for (keymap in listOf(linux, mac)) {
            for (shift in listOf(false, true)) {
                val f5 = JewelKeySequence(JewelKeyStroke(Key.F5, shift = shift))
                assertEquals(listOf(StudioActions.ClickerStart.id), keymap.keymap.actionIdsFor(f5), "F5 shift=$shift")
            }
        }
        assertEquals(KeyShortcut(Key.P, ctrl = true, shift = true), linux.keyShortcut(StudioActions.PresentMode))
    }

    @Test
    fun eachSlideOperationBindingResolvesToExactlyThatAction() {
        // (key, shift, alt), each with the primary modifier.
        val expected = mapOf(
            StudioActions.InsertSlide to listOf(Triple(Key.N, true, false)),
            StudioActions.DuplicateSlide to listOf(Triple(Key.D, true, false)),
            StudioActions.DeleteSlide to listOf(Triple(Key.Backspace, true, false), Triple(Key.Delete, true, false)),
            StudioActions.MoveSlideUp to listOf(Triple(Key.DirectionUp, false, true)),
            StudioActions.MoveSlideDown to listOf(Triple(Key.DirectionDown, false, true)),
            StudioActions.SkipSlide to listOf(Triple(Key.H, true, false)),
            StudioActions.RenameSlide to listOf(Triple(Key.R, false, true)),
            // No keys of their own: cut, copy and paste are for elements.
            StudioActions.CutSlide to emptyList(),
            StudioActions.CopySlide to emptyList(),
            StudioActions.PasteSlide to emptyList(),
        )
        assertEquals(StudioActions.SlideOperations.toSet(), expected.keys)
        for (keymap in listOf(linux, mac)) {
            for ((action, strokes) in expected) {
                val sequences = strokes.map { (key, shift, alt) ->
                    JewelKeySequence(JewelKeyStroke(key, ctrl = !keymap.isMac, meta = keymap.isMac, shift = shift, alt = alt))
                }
                assertEquals(sequences, keymap.keymap.shortcutsFor(action.id), action.title)
                for (sequence in sequences) {
                    assertEquals(listOf(action.id), keymap.keymap.actionIdsFor(sequence), "${sequence.displayText()} on ${action.title}")
                }
            }
        }
        assertEquals(KeyShortcut(Key.D, meta = true, shift = true), mac.keyShortcut(StudioActions.DuplicateSlide))
        assertEquals(KeyShortcut(Key.Backspace, ctrl = true, shift = true), linux.keyShortcut(StudioActions.DeleteSlide))
    }

    @Test
    fun shiftF6RenamesTheLayerAndBareF6StillOpensTheDetachedTimeline() {
        for (keymap in listOf(linux, mac)) {
            val shiftF6 = JewelKeySequence(JewelKeyStroke(Key.F6, shift = true))
            assertEquals(listOf(StudioActions.RenameLayer.id), keymap.keymap.actionIdsFor(shiftF6))
            assertEquals(listOf(StudioActions.DetachedTimeline.id), keymap.keymap.actionIdsFor(JewelKeySequence(JewelKeyStroke(Key.F6))))
        }
    }

    @Test
    fun ctrlYRedoIsLinuxAndWindowsOnly() {
        val ctrlY = JewelKeySequence(JewelKeyStroke(Key.Y, ctrl = true))
        assertEquals(listOf(StudioActions.Redo.id), linux.keymap.actionIdsFor(ctrlY))
        assertTrue(mac.keymap.actionIdsFor(JewelKeySequence(JewelKeyStroke(Key.Y, meta = true))).isEmpty())
    }

    @Test
    fun addAnimationIsShiftPrimaryAAndResolvesToExactlyOneAction() {
        for (keymap in listOf(linux, mac)) {
            val stroke = JewelKeyStroke(Key.A, ctrl = !keymap.isMac, meta = keymap.isMac, shift = true)
            assertEquals(listOf(StudioActions.AddAnimation.id), keymap.keymap.actionIdsFor(JewelKeySequence(stroke)))
            assertEquals(
                KeyShortcut(Key.A, ctrl = !keymap.isMac, meta = keymap.isMac, shift = true),
                keymap.keyShortcut(StudioActions.AddAnimation),
            )
        }
        assertEquals("Add Animation…", StudioActions.AddAnimation.title)
    }

    @Test
    fun everyBindingResolvesToExactlyOneAction() {
        // The one deliberate exception (#329): R restarts animated images on the stage and resets
        // the Presenter window's timer. The Story window binds only the first, the Presenter window
        // only the second, so a press never has two actions to choose from.
        // ⌘⏎ / Ctrl+Enter starts presenting (a held clicker button) and saves in an editor: the
        // editor's binding is the nearer one while it has focus, so it wins there.
        // Enter, Space, the arrows and Backspace step slides while presenting and are stage authoring
        // keys in Studio (edit text, play or pause, nudge, delete): each window enables only one.
        // The focused timeline also binds Space (play or pause), Up / Down (select a track) and Delete /
        // Backspace (delete a build): the timeline panel's binding is the nearer one, so it wins there.
        // Left / Right also move the playhead in Edit mode where PlayheadKeyScope allows it; a nudge wins
        // while it is on. Studio's splitters take no plain arrows: the Resize Panel keys move them (#200).
        fun shared(keymap: StudioKeymap): Map<JewelKeySequence, Set<JewelActionId>> {
            val enterShared = setOf(StudioActions.ClickerStart.id, StudioActions.SaveEdit.id)
            fun nudge(direction: StageNudge.Direction) = StudioActions.Nudges
                .single { it.direction == direction && it.size == StageNudge.Size.Small }.action.id
            fun plain(key: Key) = JewelKeySequence(JewelKeyStroke(key))
            return mapOf(
                plain(Key.R) to setOf(StudioActions.RestartClip.id, StudioActions.PresenterTimerReset.id),
                plain(Key.Spacebar) to setOf(StudioActions.Continue.id, StudioActions.PlayPause.id),
                plain(Key.Enter) to setOf(StudioActions.Continue.id, StudioActions.EditText.id),
                plain(Key.NumPadEnter) to setOf(StudioActions.Continue.id, StudioActions.EditText.id),
                plain(Key.Delete) to
                    setOf(StudioActions.DeleteElements.id, StudioActions.DeletePathPoint.id, StudioActions.TimelineDelete.id),
                plain(Key.Backspace) to
                    setOf(
                        StudioActions.GoBack.id,
                        StudioActions.DeleteElements.id,
                        StudioActions.DeletePathPoint.id,
                        StudioActions.TimelineDelete.id,
                    ),
                plain(Key.DirectionRight) to
                    setOf(
                        StudioActions.Advance.id,
                        nudge(StageNudge.Direction.Right),
                        StudioActions.PlayheadNextStep.id,
                    ),
                plain(Key.DirectionDown) to
                    setOf(StudioActions.Advance.id, nudge(StageNudge.Direction.Down), StudioActions.TimelineNextTrack.id),
                plain(Key.DirectionLeft) to
                    setOf(
                        StudioActions.GoBack.id,
                        nudge(StageNudge.Direction.Left),
                        StudioActions.PlayheadPreviousStep.id,
                    ),
                plain(Key.DirectionUp) to
                    setOf(StudioActions.GoBack.id, nudge(StageNudge.Direction.Up), StudioActions.TimelinePreviousTrack.id),
            ) + listOf(Key.Enter, Key.NumPadEnter).associate { key ->
                JewelKeySequence(JewelKeyStroke(key, ctrl = !keymap.isMac, meta = keymap.isMac)) to enterShared
            } + mapOf(
                // ⌘A / Ctrl+A selects the stage's elements, or the timeline's tracks while it has focus.
                JewelKeySequence(JewelKeyStroke(Key.A, ctrl = !keymap.isMac, meta = keymap.isMac)) to
                    setOf(StudioActions.SelectAllElements.id, StudioActions.TimelineSelectAll.id),
                // ⌘V / Ctrl+V pastes the stage's elements, or text into the text edited on the stage while it has focus.
                JewelKeySequence(JewelKeyStroke(Key.V, ctrl = !keymap.isMac, meta = keymap.isMac)) to
                    setOf(StudioActions.PasteElements.id, StudioActions.PasteText.id),
            )
        }
        for (keymap in listOf(linux, mac)) {
            val windowScoped = shared(keymap)
            for (definition in keymap.definitions()) {
                for (sequence in definition.defaultShortcuts) {
                    val shared = windowScoped[sequence]
                    if (shared != null) {
                        assertEquals(shared, keymap.keymap.actionIdsFor(sequence).toSet(), "${sequence.displayText()} conflicts")
                        continue
                    }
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
    fun presentingKeysAreKeymapActions() {
        fun actions(keymap: StudioKeymap, stroke: JewelKeyStroke) = keymap.keymap.actionIdsFor(JewelKeySequence(stroke))
        for (keymap in listOf(linux, mac)) {
            assertEquals(listOf(StudioActions.NextStep.id), actions(keymap, JewelKeyStroke(Key.PageDown)))
            assertEquals(listOf(StudioActions.PreviousStep.id), actions(keymap, JewelKeyStroke(Key.PageUp)))
            // Studio's stage binds these keys too (play or pause, edit text): see everyBindingResolvesToExactlyOneAction.
            assertEquals(
                setOf(StudioActions.Continue.id, StudioActions.PlayPause.id),
                actions(keymap, JewelKeyStroke(Key.Spacebar)).toSet(),
            )
            for (key in listOf(Key.Enter, Key.NumPadEnter)) {
                assertEquals(setOf(StudioActions.Continue.id, StudioActions.EditText.id), actions(keymap, JewelKeyStroke(key)).toSet())
            }
            assertEquals(listOf(StudioActions.Blackout.id), actions(keymap, JewelKeyStroke(Key.B)))
            assertEquals(listOf(StudioActions.Blackout.id), actions(keymap, JewelKeyStroke(Key.Period)))
            assertEquals(listOf(StudioActions.Whiteout.id), actions(keymap, JewelKeyStroke(Key.W)))
            assertEquals(listOf(StudioActions.PresenterRestartClip.id), actions(keymap, JewelKeyStroke(Key.R, shift = true)))
        }
        assertEquals(
            listOf(StudioActions.NotesFontLarger.id),
            actions(mac, JewelKeyStroke(Key.Equals, meta = true)),
        )
        assertEquals(
            listOf(StudioActions.NotesFontSmaller.id),
            actions(linux, JewelKeyStroke(Key.Minus, ctrl = true)),
        )
    }

    @Test
    fun commandGateRunsAnActionOncePerKeyEvent() {
        val source = JPanel()
        fun keyPress() = KeyEvent(source, KeyEvent.KEY_PRESSED, 0L, 0, KeyEvent.VK_F8, KeyEvent.CHAR_UNDEFINED)
        var current: AWTEvent? = null
        val gate = StudioCommandGate(currentEvent = { current })
        var runs = 0
        val id = StudioActions.Issues.id

        // One key press: the binding runs, and an accelerator that saw the same key event does not.
        current = keyPress()
        assertTrue(gate.run(id, StudioCommandGate.Origin.Keyboard) { runs++ })
        assertFalse(gate.run(id, StudioCommandGate.Origin.Menu) { runs++ }, "the same key event runs the action once")
        assertTrue(gate.run(StudioActions.Timeline.id, StudioCommandGate.Origin.Keyboard) { runs++ }, "another action runs")
        assertEquals(2, runs)

        // A menu click is a mouse event: it runs at once after the key press, with no wait and no key release.
        current = MouseEvent(source, MouseEvent.MOUSE_RELEASED, 0L, 0, 1, 1, 1, false, MouseEvent.BUTTON1)
        assertTrue(gate.run(id, StudioCommandGate.Origin.Menu) { runs++ }, "a menu click right after the key runs")
        assertTrue(gate.run(id, StudioCommandGate.Origin.Menu) { runs++ }, "a second click runs")
        // A click sent off the event thread, or by Swing's doClick in an invocation event, runs too.
        current = null
        assertTrue(gate.run(id, StudioCommandGate.Origin.Menu) { runs++ })
        assertEquals(5, runs)

        // Each new key event (a second press or an auto-repeat) runs, whichever route sees it first.
        current = keyPress()
        assertTrue(gate.run(id, StudioCommandGate.Origin.Menu) { runs++ }, "a key that only the menu bar sees runs")
        assertFalse(gate.run(id, StudioCommandGate.Origin.Keyboard) { runs++ })
        current = keyPress()
        assertTrue(gate.run(id, StudioCommandGate.Origin.Keyboard) { runs++ }, "an auto-repeat runs")
        assertEquals(7, runs)
    }

    @Test
    fun primaryUpAndDownStepOneSlideWithOneActionEach() {
        for (keymap in listOf(linux, mac)) {
            fun primary(key: Key) = JewelKeySequence(JewelKeyStroke(key, ctrl = !keymap.isMac, meta = keymap.isMac))
            assertEquals(listOf(StudioActions.NextSlide.id), keymap.keymap.actionIdsFor(primary(Key.DirectionDown)))
            assertEquals(listOf(StudioActions.PreviousSlide.id), keymap.keymap.actionIdsFor(primary(Key.DirectionUp)))
        }
        assertEquals(KeyShortcut(Key.DirectionDown, meta = true), mac.keyShortcut(StudioActions.NextSlide))
        assertEquals(KeyShortcut(Key.DirectionUp, ctrl = true), linux.keyShortcut(StudioActions.PreviousSlide))
        // Page Up / Page Down stay one build step: clickers send them.
        assertEquals(listOf(StudioActions.NextStep.id), mac.keymap.actionIdsFor(JewelKeySequence(JewelKeyStroke(Key.PageDown))))
    }

    @Test
    fun cmdArrowsGoToTheTimelineStartAndEndOnMacOnly() {
        val cmdLeft = JewelKeySequence(JewelKeyStroke(Key.DirectionLeft, meta = true))
        val cmdRight = JewelKeySequence(JewelKeyStroke(Key.DirectionRight, meta = true))
        assertEquals(listOf(StudioActions.TimelineGoToStart.id), mac.keymap.actionIdsFor(cmdLeft))
        assertEquals(listOf(StudioActions.TimelineGoToEnd.id), mac.keymap.actionIdsFor(cmdRight))
        for (keymap in listOf(linux, mac)) {
            val home = JewelKeySequence(JewelKeyStroke(Key.MoveHome))
            assertEquals(listOf(StudioActions.TimelineGoToStart.id), keymap.keymap.actionIdsFor(home))
        }
        val ctrlLeft = JewelKeySequence(JewelKeyStroke(Key.DirectionLeft, ctrl = true))
        assertTrue(linux.keymap.actionIdsFor(ctrlLeft).isEmpty(), "Ctrl+← stays word-left on Linux and Windows")
    }

    @Test
    fun numPadKeysResolveToTheSameActionsAsTheirMainKeys() {
        for (keymap in listOf(linux, mac)) {
            val isMac = keymap.isMac
            fun actions(key: Key, primary: Boolean = false, alt: Boolean = false) = keymap.keymap.actionIdsFor(
                JewelKeySequence(JewelKeyStroke(key, ctrl = primary && !isMac, meta = primary && isMac, alt = alt)),
            ).toSet()
            val twins = listOf(
                Triple(Key.Enter, Key.NumPadEnter, false),
                Triple(Key.Enter, Key.NumPadEnter, true),
                Triple(Key.Zero, Key.NumPad0, false),
                Triple(Key.Minus, Key.NumPadSubtract, false),
                Triple(Key.Minus, Key.NumPadSubtract, true),
                Triple(Key.Plus, Key.NumPadAdd, false),
                Triple(Key.Plus, Key.NumPadAdd, true),
                Triple(Key.Equals, Key.NumPadEquals, false),
                Triple(Key.Period, Key.NumPadDot, false),
                Triple(Key.Slash, Key.NumPadDivide, true),
            )
            for ((main, numPad, primary) in twins) {
                val expected = actions(main, primary)
                assertTrue(expected.isNotEmpty(), "$main (primary=$primary) has a binding")
                assertEquals(expected, actions(numPad, primary), "$numPad (primary=$primary) on ${if (isMac) "macOS" else "Linux"}")
            }
            val digits = listOf(Key.One, Key.Five, Key.Nine)
            val numPadDigits = listOf(Key.NumPad1, Key.NumPad5, Key.NumPad9)
            for ((main, numPad) in digits.zip(numPadDigits)) {
                assertEquals(actions(main, primary = true, alt = true), actions(numPad, primary = true, alt = true))
            }
            // The menu accelerator and the shortcut text stay on the main key.
            assertEquals(Key.Zero, keymap.strokeFor(StudioActions.TimelineFit)?.key)
        }
    }

    @Test
    fun allShortcutsTextJoinsEveryBindingOfSeveralActions() {
        val next = arrayOf(StudioActions.Advance, StudioActions.NextStep, StudioActions.Continue)
        assertEquals("→ / ↓ / ⇟ / Space / ⏎", mac.allShortcutsText(*next))
        assertEquals("Right / Down / Page Down / Space / Enter", linux.allShortcutsText(*next))
        assertEquals("← / ↑ / ⌫ / ⇞", mac.allShortcutsText(StudioActions.GoBack, StudioActions.PreviousStep))
        // Numpad twins and keys two actions share are listed once.
        assertEquals("= / ⇧= / + / ⇧+", mac.allShortcutsText(StudioActions.TimelineZoomIn, StudioActions.TimelineZoomIn))
        assertEquals("C / ⇧⌘M", mac.allShortcutsText(StudioActions.PinReviewComment))
        assertEquals(null, mac.allShortcutsText(StudioActions.ExportPdf))
    }

    @Test
    fun shortcutTextUsesTheKeymapsOwnOsNotation() {
        assertEquals("⌘G", mac.shortcutText(StudioActions.JumpToSlide))
        assertEquals("Ctrl+G", linux.shortcutText(StudioActions.JumpToSlide))
    }

    @Test
    fun everyDeleteHintShowsTheKeyboardsOwnDeleteKey() {
        for (action in listOf(StudioActions.DeleteElements, StudioActions.DeletePathPoint, StudioActions.TimelineDelete)) {
            assertEquals("⌫", mac.shortcutText(action), "${action.id} on macOS")
            assertEquals("Delete", linux.shortcutText(action), "${action.id} on Linux")
        }
    }

    @Test
    fun shortcutReferenceLeavesOutTheNumPadTwins() {
        for (isMac in listOf(false, true)) {
            val keys = StudioShortcutReference.rows(isMac).flatMap { it.keys }
            assertTrue(keys.none { "NumPad" in it || "⌨" in it }, "numpad twins listed: $keys")
        }
    }

    @Test
    fun newCommandsHaveRegistryBindingsOnBothSystems() {
        assertEquals(KeyShortcut(Key.RightBracket, meta = true, shift = true), mac.keyShortcut(StudioActions.BringElementsToFront))
        assertEquals(KeyShortcut(Key.LeftBracket, meta = true, shift = true), mac.keyShortcut(StudioActions.SendElementsToBack))
        assertEquals(KeyShortcut(Key.RightBracket, ctrl = true, shift = true), linux.keyShortcut(StudioActions.BringElementsToFront))
        assertEquals(KeyShortcut(Key.LeftBracket, ctrl = true, shift = true), linux.keyShortcut(StudioActions.SendElementsToBack))
        assertEquals(KeyShortcut(Key.T, meta = true, shift = true), mac.keyShortcut(StudioActions.AddTransition))
        assertEquals(KeyShortcut(Key.T, ctrl = true, shift = true), linux.keyShortcut(StudioActions.AddTransition))
        assertTrue(StudioActions.BringElementsToFront in StudioActions.StageAuthoring)
        assertTrue(StudioActions.SendElementsToBack in StudioActions.StageAuthoring)
    }

    @Test
    fun jumpToSlideAnswersCmdGAndCmdK() {
        for ((keymap, ctrl) in listOf(linux to true, mac to false)) {
            for (key in listOf(Key.G, Key.K)) {
                val stroke = JewelKeySequence(JewelKeyStroke(key, ctrl = ctrl, meta = !ctrl))
                assertEquals(
                    listOf(StudioActions.JumpToSlide.id),
                    keymap.keymap.actionIdsFor(stroke),
                    "$stroke opens Jump to Slide",
                )
            }
        }
        assertEquals("⌘G / ⌘K", mac.allShortcutsText(StudioActions.JumpToSlide))
    }

    @Test
    fun pinACommentLeavesCmdMToTheSystem() {
        for (keymap in listOf(linux, mac)) {
            val plain = keymap.keymap.shortcutsFor(StudioActions.PinReviewComment.id).map { it.first }
            assertTrue(plain.none { it.key == Key.M && !it.shift }, "Pin a Comment keeps off ⌘M / Ctrl+M: $plain")
        }
    }

    @Test
    fun panelTogglesListANoFnChordFirstOnMacAndKeepTheirFunctionKey() {
        val panels = mapOf(
            StudioActions.PresenterView to Key.F2,
            StudioActions.SwitchReviewEdit to Key.F3,
            StudioActions.ReviewPanel to Key.F4,
            StudioActions.DetachedTimeline to Key.F6,
            StudioActions.DeckTheme to Key.F7,
            StudioActions.Issues to Key.F8,
            StudioActions.Timeline to Key.F9,
        )
        for ((action, fn) in panels) {
            val macKeys = mac.keymap.shortcutsFor(action.id).map { it.first }
            assertTrue(macKeys.first().meta && macKeys.first().alt, "${action.title}: ⌥⌘ chord first on macOS: $macKeys")
            assertTrue(macKeys.any { it.key == fn }, "${action.title} keeps $fn on macOS")
            // Ctrl+Alt+letter is taken by Linux desktops, so Linux and Windows keep only the function key.
            assertEquals(listOf(fn), linux.keymap.shortcutsFor(action.id).map { it.first.key }, action.title)
        }
    }

    @Test
    fun resizePanelKeysAreIntelliJsResizeToolWindowKeys() {
        val keys = mapOf(
            StudioActions.ResizePanelLeft to Key.DirectionLeft,
            StudioActions.ResizePanelRight to Key.DirectionRight,
            StudioActions.ResizePanelUp to Key.DirectionUp,
            StudioActions.ResizePanelDown to Key.DirectionDown,
            StudioActions.ResizePanelToMinimum to Key.MoveHome,
            StudioActions.ResizePanelToMaximum to Key.MoveEnd,
        )
        for ((action, key) in keys) {
            // ⌃⌥ and the key on macOS; Ctrl+Alt+Shift and the key on Linux and Windows.
            assertEquals(listOf(JewelKeyStroke(key, ctrl = true, alt = true)), mac.keymap.shortcutsFor(action.id).map { it.first }, action.title)
            assertEquals(
                listOf(JewelKeyStroke(key, ctrl = true, alt = true, shift = true)),
                linux.keymap.shortcutsFor(action.id).map { it.first },
                action.title,
            )
        }
    }
}
