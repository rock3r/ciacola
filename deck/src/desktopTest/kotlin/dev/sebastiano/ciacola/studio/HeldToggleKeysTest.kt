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
import kotlin.test.assertTrue
import org.jetbrains.jewel.foundation.ExperimentalJewelApi

/**
 * One press of a key that turns a panel or a mode on or off acts once, however long the key is held,
 * and so does Skip Slide. Each hold sends an even number of key-downs, so a key that toggles on every
 * repeat ends where it started.
 */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class, ExperimentalJewelApi::class)
class HeldToggleKeysTest {

    private class FakeWindow(focused: Boolean) : WindowInfo {
        override var isWindowFocused: Boolean by mutableStateOf(focused)
    }

    private class Stroke(val key: Key, val ctrl: Boolean = false, val shift: Boolean = false)

    /** The Story window and a second window that has Studio's commands, such as the detached timeline's. */
    private class Studio(private val test: ComposeUiTest) {
        private var now = 10_000L
        private val story = FakeWindow(focused = true)
        private val other = FakeWindow(focused = false)
        private val keyPresses = StudioKeyPresses { now }
        private val store = createLoadedTestDeckStore()
        var reviewSwitches = 0
        var reviewPanelToggles = 0
        var timelineToggles = 0
        var detachedToggles = 0
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store, specimens = AllDocumentDecks.foundation.specimens),
            elementController = DocumentElementInspectorController(store = store),
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store, specimens = AllDocumentDecks.foundation.specimens),
            keymap = StudioKeymap(isMac = false),
            keyPresses = keyPresses,
        ).also {
            it.onToggleReviewInspect = { reviewSwitches++ }
            it.onToggleReviewPanel = { reviewPanelToggles++ }
            it.isReviewPanelOpenProvider = { true }
            it.onToggleDockedTimeline = { timelineToggles++ }
            it.onToggleDetachedTimeline = { detachedToggles++ }
        }

        val skippedSlides: Int get() = workspace.store.document.slides.count { it.skipped }

        fun show() {
            test.setContent {
                CompositionLocalProvider(LocalStudioKeyPresses provides keyPresses) {
                    Column {
                        for ((tag, window) in listOf(STORY to story, OTHER to other)) {
                            CompositionLocalProvider(LocalWindowInfo provides window) {
                                StudioShortcutRoot(rememberStudioShortcutHost(workspace.keymap), Modifier.size(400.dp, 200.dp)) {
                                    Box(Modifier.studioCommandBindings(workspace).size(100.dp).testTag(tag).focusable())
                                }
                            }
                        }
                    }
                }
            }
            focus(STORY)
        }

        private fun focus(tag: String) {
            test.onNodeWithTag(tag).requestFocus()
            test.waitForIdle()
        }

        fun down(stroke: Stroke, tag: String = STORY) = send(stroke, KeyEventType.KeyDown, tag)

        fun up(stroke: Stroke, tag: String = STORY) = send(stroke, KeyEventType.KeyUp, tag)

        private fun send(stroke: Stroke, type: KeyEventType, tag: String) {
            now += 60
            test.onNodeWithTag(tag).performKeyPress(
                KeyEvent(stroke.key, type, isCtrlPressed = stroke.ctrl, isShiftPressed = stroke.shift),
            )
            test.waitForIdle()
        }

        fun tap(stroke: Stroke) {
            down(stroke)
            up(stroke)
        }

        /** Four key-downs of one press, then its key-up. */
        fun hold(stroke: Stroke) {
            repeat(4) { down(stroke) }
            up(stroke)
        }

        /** No window has the focus for [millis], then the Story window has it. A key-up in between is lost. */
        fun moveFocusToTheStoryWindow(millis: Long) {
            changeFocusedWindow(null)
            now += millis
            changeFocusedWindow(story)
            focus(STORY)
        }

        fun moveFocusToTheOtherWindow() {
            changeFocusedWindow(null)
            now += 200
            changeFocusedWindow(other)
            focus(OTHER)
        }

        private fun changeFocusedWindow(window: FakeWindow?) {
            story.isWindowFocused = window === story
            other.isWindowFocused = window === other
            keyPresses.focusedWindowListener.propertyChange(PropertyChangeEvent(this, "focusedWindow", null, window))
            test.waitForIdle()
        }
    }

    private fun withStudio(block: Studio.() -> Unit) = runComposeUiTest {
        Studio(this).apply {
            show()
            block()
        }
    }

    /** Holds [stroke], then presses it twice more, and checks how often [runs] says that it acted. */
    private fun Studio.checkActsOncePerPress(name: String, stroke: Stroke, runs: () -> Int) {
        val before = runs()
        hold(stroke)
        assertEquals(before + 1, runs(), "one held press of $name acts once")
        tap(stroke)
        tap(stroke)
        assertEquals(before + 3, runs(), "two quick presses of $name act twice")
    }

    @Test
    fun aHeldKeyThatAHostHandlesActsOncePerPress() = withStudio {
        checkActsOncePerPress("Switch Between Review and Edit", Stroke(Key.F3)) { reviewSwitches }
        checkActsOncePerPress("Review Panel", Stroke(Key.F4)) { reviewPanelToggles }
        checkActsOncePerPress("Timeline Tracks", Stroke(Key.F9)) { timelineToggles }
        checkActsOncePerPress("Detached Timeline", Stroke(Key.F6)) { detachedToggles }
    }

    @Test
    fun aHeldPanelKeyDoesNotFlipThePanelBack() = withStudio {
        val panels = listOf<Triple<String, Stroke, () -> Boolean>>(
            Triple("Issues", Stroke(Key.F8)) { workspace.issuesDockOpen },
            Triple("Deck Theme", Stroke(Key.F7)) { workspace.themeSheetOpen },
            Triple("Overview", Stroke(Key.O, ctrl = true, shift = true)) { workspace.overview.isVisible },
        )
        for ((name, stroke, isOpen) in panels) {
            hold(stroke)
            assertTrue(isOpen(), "a held press opens $name")
            hold(stroke)
            assertFalse(isOpen(), "the next one closes $name")
            tap(stroke)
            tap(stroke)
            assertFalse(isOpen(), "two quick presses open and close $name")
        }
    }

    @Test
    fun aHeldKeyDoesNotActAgainInTheWindowThatItOpens() = withStudio {
        val keys = listOf<Triple<String, Stroke, () -> Int>>(
            Triple("Switch Between Review and Edit", Stroke(Key.F3)) { reviewSwitches },
            Triple("Timeline Tracks", Stroke(Key.F9)) { timelineToggles },
            Triple("Detached Timeline", Stroke(Key.F6)) { detachedToggles },
        )
        for ((name, stroke, runs) in keys) {
            moveFocusToTheStoryWindow(millis = 200)
            down(stroke)
            assertEquals(1, runs(), "$name acts on the key-down")
            moveFocusToTheOtherWindow()
            repeat(3) { down(stroke, OTHER) }
            up(stroke, OTHER)
            assertEquals(1, runs(), "the repeats of $name do nothing in the other window")
            down(stroke, OTHER)
            up(stroke, OTHER)
            assertEquals(2, runs(), "a new press of $name works there")
        }
    }

    @Test
    fun aPressAfterALostKeyUpWorks() = withStudio {
        val overview = Stroke(Key.O, ctrl = true, shift = true)
        down(overview)
        assertTrue(workspace.overview.isVisible)
        moveFocusToTheStoryWindow(300)
        tap(overview)
        assertFalse(workspace.overview.isVisible, "the window lost the focus, so this is a new press")

        val timeline = Stroke(Key.F9)
        down(timeline)
        moveFocusToTheStoryWindow(StudioKeyPresses.REPEAT_QUIET_MILLIS)
        down(Stroke(Key.F12))
        up(Stroke(Key.F12))
        tap(timeline)
        assertEquals(2, timelineToggles, "another key came between, so this is a new press")
    }

    @Test
    fun aHeldSkipSlideSkipsOneSlide() = withStudio {
        val slides = workspace.store.document.slides
        assertTrue(slides.size >= 3 && slides.none { it.skipped }, "the deck has slides to skip")
        workspace.showSlide(slides[0].id)
        val skip = Stroke(Key.H, ctrl = true, shift = true)

        down(skip)
        assertEquals(1, skippedSlides)
        assertEquals(slides[1].id, workspace.presentedSlideId, "the next slide shows, so a repeat would skip that one")
        repeat(3) { down(skip) }
        up(skip)
        assertEquals(1, skippedSlides, "one press skips one slide")

        tap(skip)
        assertEquals(listOf(slides[0].id, slides[1].id), workspace.store.document.slides.filter { it.skipped }.map { it.id })
    }

    @Test
    fun aHeldAddBuildStepAddsOneStep() = withStudio {
        workspace.showSlide(workspace.store.document.slides[0].id)
        checkActsOncePerPress("Add Build Step", Stroke(Key.B, ctrl = true, shift = true)) {
            workspace.store.document.slides[0].beats.size
        }
    }

    @Test
    fun aHeldDuplicateSlideStillRepeats() = withStudio {
        val before = workspace.store.document.slides.size
        val duplicate = Stroke(Key.D, ctrl = true, shift = true)
        down(duplicate)
        down(duplicate)
        up(duplicate)
        assertEquals(before + 2, workspace.store.document.slides.size)
    }

    private companion object {
        const val STORY = "story"
        const val OTHER = "other"
    }
}
