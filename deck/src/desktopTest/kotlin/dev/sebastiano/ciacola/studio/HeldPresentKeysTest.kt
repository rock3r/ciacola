package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.shortcut.LocalStudioKeyPresses
import dev.sebastiano.ciacola.ui.shortcut.StudioKeyPresses
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.shortcut.StudioShortcutRoot
import dev.sebastiano.ciacola.ui.shortcut.rememberStudioShortcutHost
import java.beans.PropertyChangeEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import org.jetbrains.jewel.foundation.ExperimentalJewelApi

/**
 * One press of a key that starts or stops presenting, or opens the Presenter window, acts once (#327):
 * going full screen takes the focus away for a while, and the held key goes on repeating afterwards.
 */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class, ExperimentalJewelApi::class)
class HeldPresentKeysTest {
    private class FakeWindow(focused: Boolean) : WindowInfo {
        override var isWindowFocused: Boolean by mutableStateOf(focused)
    }

    private class Stroke(val key: Key, val ctrl: Boolean = false, val shift: Boolean = false) {
        override fun toString() = "$key (ctrl=$ctrl, shift=$shift)"
    }

    /** The slides window and the Presenter window, each with its own shortcut host, as in the app. */
    private class Studio(private val test: ComposeUiTest) {
        var now = 10_000L
        val slides = FakeWindow(focused = true)
        val presenter = FakeWindow(focused = false)
        private val keyPresses = StudioKeyPresses { now }
        private val store = createLoadedTestDeckStore()
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store, specimens = AllDocumentDecks.foundation.specimens),
            elementController = DocumentElementInspectorController(store = store),
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store, specimens = AllDocumentDecks.foundation.specimens),
            keymap = StudioKeymap(isMac = false),
            keyPresses = keyPresses,
        )

        fun show() {
            test.setContent {
                CompositionLocalProvider(LocalStudioKeyPresses provides keyPresses) {
                    Column {
                        for ((tag, window) in listOf(SLIDES to slides, PRESENTER to presenter)) {
                            CompositionLocalProvider(LocalWindowInfo provides window) {
                                StudioShortcutRoot(rememberStudioShortcutHost(workspace.keymap), Modifier.size(400.dp, 200.dp)) {
                                    val keys = if (tag == SLIDES) {
                                        Modifier.studioCommandBindings(workspace).studioStageBindings(workspace, true)
                                    } else {
                                        Modifier.presenterWindowCommandBindings(workspace)
                                    }
                                    Box(keys.size(100.dp).testTag(tag).focusable())
                                }
                            }
                        }
                    }
                }
            }
            focus(SLIDES)
        }

        fun focus(tag: String) {
            test.onNodeWithTag(tag).requestFocus()
            test.waitForIdle()
        }

        fun send(tag: String, stroke: Stroke, type: KeyEventType) {
            test.onNodeWithTag(tag).performKeyPress(
                KeyEvent(stroke.key, type, isCtrlPressed = stroke.ctrl, isShiftPressed = stroke.shift),
            )
            test.waitForIdle()
        }

        /** No window has the focus for [millis], then [to] has it. The key hears nothing meanwhile. */
        fun loseFocusFor(millis: Long, to: FakeWindow = slides) {
            changeFocusedWindow(null)
            now += millis
            changeFocusedWindow(to)
        }

        private fun changeFocusedWindow(window: FakeWindow?) {
            slides.isWindowFocused = window === slides
            presenter.isWindowFocused = window === presenter
            keyPresses.focusedWindowListener.propertyChange(PropertyChangeEvent(this, "focusedWindow", null, window))
            test.waitForIdle()
        }

        fun repeats(tag: String, stroke: Stroke) = repeat(25) {
            now += 60
            send(tag, stroke, KeyEventType.KeyDown)
        }

        fun tap(tag: String, stroke: Stroke) {
            send(tag, stroke, KeyEventType.KeyDown)
            now += 80
            send(tag, stroke, KeyEventType.KeyUp)
            now += 300
        }
    }

    private fun withStudio(block: Studio.() -> Unit) = runComposeUiTest {
        Studio(this).apply {
            show()
            block()
        }
    }

    /** Holds [stroke] through a full screen change that takes the focus for longer than a host's latch lasts. */
    private fun Studio.holdThroughFullScreenChange(tag: String, stroke: Stroke, expected: StudioMode) {
        send(tag, stroke, KeyEventType.KeyDown)
        assertEquals(expected, workspace.mode, "$stroke in the $tag window acts on the key-down")
        now += 100
        loseFocusFor(1_600, to = if (tag == SLIDES) slides else presenter)
        repeats(tag, stroke)
        assertEquals(expected, workspace.mode, "$stroke held in the $tag window acts once")
        assertFalse(workspace.overview.isVisible, "$stroke held in the $tag window does not open the Overview")
        send(tag, stroke, KeyEventType.KeyUp)
        now += 200
        assertEquals(expected, workspace.mode, "releasing $stroke does nothing")
    }

    @Test
    fun aHeldStartKeyActsOncePerPressInBothWindows() = withStudio {
        for (tag in listOf(SLIDES, PRESENTER)) {
            focus(tag)
            for (stroke in listOf(Stroke(Key.F5), Stroke(Key.F5, shift = true), Stroke(Key.Enter, ctrl = true))) {
                holdThroughFullScreenChange(tag, stroke, StudioMode.Present)
                holdThroughFullScreenChange(tag, stroke, StudioMode.Edit)
            }
        }
    }

    @Test
    fun aHeldEscLeavesPresentOnceAndDoesNothingElseInBothWindows() = withStudio {
        // The slides window is still full screen just after Present ends, and Esc opens the Overview there.
        workspace.isFullscreenPresenting = true
        for (tag in listOf(SLIDES, PRESENTER)) {
            focus(tag)
            holdThroughFullScreenChange(tag, Stroke(Key.P, ctrl = true, shift = true), StudioMode.Present)
            holdThroughFullScreenChange(tag, Stroke(Key.Escape), StudioMode.Edit)
        }
    }

    @Test
    fun aHeldPresenterViewKeyTogglesOnceWhenTheFocusMovesToTheNewWindow() = withStudio {
        var toggles = 0
        workspace.onTogglePresenter = { toggles++ }
        val f2 = Stroke(Key.F2)

        send(SLIDES, f2, KeyEventType.KeyDown)
        loseFocusFor(1_600, to = presenter)
        focus(PRESENTER)
        repeats(PRESENTER, f2)
        send(PRESENTER, f2, KeyEventType.KeyUp)
        assertEquals(1, toggles, "one press opens the window and does not close it again")

        tap(PRESENTER, f2)
        assertEquals(2, toggles, "the next press closes it")
    }

    @Test
    fun aNewPressWorksAfterTheSystemDroppedTheKeyUp() = withStudio {
        val f5 = Stroke(Key.F5)
        send(SLIDES, f5, KeyEventType.KeyDown)
        assertEquals(StudioMode.Present, workspace.mode)
        loseFocusFor(700)
        now += StudioKeyPresses.REPEAT_QUIET_MILLIS

        tap(SLIDES, f5)
        assertEquals(StudioMode.Edit, workspace.mode, "the key was quiet, so this is a new press")
    }

    @Test
    fun aPressTooSoonAfterADroppedKeyUpIsIgnoredOnlyOnce() = withStudio {
        val f5 = Stroke(Key.F5)
        send(SLIDES, f5, KeyEventType.KeyDown)
        loseFocusFor(700)
        now += 500

        tap(SLIDES, f5)
        assertEquals(StudioMode.Present, workspace.mode, "it cannot be told from a repeat")
        tap(SLIDES, f5)
        assertEquals(StudioMode.Edit, workspace.mode, "its key-up ended the wait")
    }

    @Test
    fun anotherKeyEndsAPressWhoseKeyUpWasDropped() = withStudio {
        send(SLIDES, Stroke(Key.F5), KeyEventType.KeyDown)
        assertEquals(StudioMode.Present, workspace.mode)
        loseFocusFor(300)

        tap(SLIDES, Stroke(Key.Escape))
        assertEquals(StudioMode.Edit, workspace.mode, "Esc is a press of its own")
        tap(SLIDES, Stroke(Key.F5))
        assertEquals(StudioMode.Present, workspace.mode, "and F5 is new again")
    }

    private companion object {
        const val SLIDES = "slides"
        const val PRESENTER = "presenter"
    }
}
