package dev.sebastiano.ciacola.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.bnorm.storyboard.text.Text as StoryText
import dev.sebastiano.ciacola.qa.qaAutomatorRule
import dev.sebastiano.ciacola.qa.runOnEdt
import dev.sebastiano.ciacola.ui.AuthoringTextInputFocusTracker
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.CiacolaJewelWindow
import dev.sebastiano.ciacola.ui.LocalAuthoringTextInputTracker
import dev.sebastiano.ciacola.ui.decorateInTheme
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import dev.sebastiano.spectre.core.ComposeAutomator
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Window
import java.awt.event.KeyEvent
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference
import javax.swing.JDialog
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.JewelFlags
import org.jetbrains.jewel.ui.component.TextField
import org.junit.Rule

/**
 * A click outside a review popup closes it and also does what it does on its own: a text field gets
 * and keeps the keyboard, and another pin opens and stays open.
 *
 * As in the app, the popups are native windows here, so a click outside one also reaches the control
 * under the pointer. A popup inside the Studio window would take that click for itself.
 */
@OptIn(ExperimentalJewelApi::class)
class ReviewPopupClickOutsideSpectreTest {

    @get:Rule
    val automatorRule = qaAutomatorRule()

    private class Scene(val automator: ComposeAutomator) {
        val coordinator = ReviewStageCoordinator()
        val textInputs = AuthoringTextInputFocusTracker()
        val fieldState = TextFieldState()
        val windowRef = AtomicReference<ComposeWindow?>()

        init {
            // As in the app: an open composer or pin counts as a text input too.
            coordinator.isExternalTextInputActiveProvider = {
                textInputs.hasFocusedTextInput ||
                    coordinator.pendingSelection != null ||
                    coordinator.selectedPinCommentId != null
            }
        }
    }

    @Test
    fun aTextFieldClickedToCloseTheComposerKeepsTheKeyboard(): Unit = runSpectreTest(timeout = 120.seconds) {
        withComposerOpen {
            clickInStudio(FIELD_TAG)
            automator.waitUntil(description = "the click closes the composer", timeout = 5.seconds) {
                coordinator.pendingSelection == null
            }
            // Past the frame in which the stage may ask for the keyboard.
            delay(500)
            automator.waitForIdle()

            assertFalse(runOnEdt { coordinator.stageHasFocus }, "the stage must not take the keyboard from the field")
            automator.typeText("320")
            automator.waitForIdle()
            assertEquals("320", runOnEdt { fieldState.text.toString() }, "typing goes to the clicked field")
        }
    }

    @Test
    fun theStageGetsTheKeyboardWhenEscClosesTheComposer(): Unit = runSpectreTest(timeout = 120.seconds) {
        withComposerOpen {
            automator.pressKey(KeyEvent.VK_ESCAPE)
            automator.waitUntil(description = "Esc closes the composer", timeout = 5.seconds) {
                coordinator.pendingSelection == null
            }
            automator.waitUntil(description = "the stage has the keyboard", timeout = 5.seconds) {
                coordinator.stageHasFocus
            }
        }
    }

    @Test
    fun clickingAnotherPinWhileAPinIsOpenOpensThatPin(): Unit = runSpectreTest(timeout = 120.seconds) {
        withStudio {
            openFirstPin()
            clickInStudio("ciacola-review-pin-2")
            assertOnlyPinOpen("rc-second")
        }
    }

    @Test
    fun clickingAPinWhileTheComposerIsOpenOpensThatPin(): Unit = runSpectreTest(timeout = 120.seconds) {
        withComposerOpen {
            clickInStudio("ciacola-review-pin-1")
            assertOnlyPinOpen("rc-first")
        }
    }

    @Test
    fun clickingThePinWhosePopupIsOpenClosesIt(): Unit = runSpectreTest(timeout = 120.seconds) {
        withStudio {
            openFirstPin()
            clickInStudio("ciacola-review-pin-1")
            assertOnlyPinOpen(null)
        }
    }

    private suspend fun Scene.openFirstPin() {
        automator.click(automator.waitForNode(tag = "ciacola-review-pin-1", timeout = 10.seconds))
        automator.waitForNode(tag = "ciacola-review-pin-popup", timeout = 10.seconds)
        awaitPopupWindow()
        assertEquals("rc-first", runOnEdt { coordinator.selectedPinCommentId }, "the first pin is open")
    }

    /** Checks the open pin after the click's own late close request has run. */
    private suspend fun Scene.assertOnlyPinOpen(id: String?) {
        delay(500)
        automator.waitForIdle()
        assertEquals(id, runOnEdt { coordinator.selectedPinCommentId }, "the open pin")
        assertNull(runOnEdt { coordinator.pendingSelection }, "no composer is open")
    }

    private suspend fun Scene.clickInStudio(tag: String) {
        val node = automator.waitForNode(tag = tag, timeout = 5.seconds)
        automator.focusWindow(node)
        // Longer than the time after an application switch in which a click does not close the composer.
        delay(700)
        automator.click(node)
    }

    private suspend fun Scene.awaitPopupWindow(): Window {
        var popupWindow: Window? = null
        automator.waitUntil(description = "the popup opens in its own window", timeout = 5.seconds) {
            popupWindow = windowRef.get()?.ownedWindows?.firstOrNull { it is JDialog && it.isShowing }
            popupWindow != null
        }
        return checkNotNull(popupWindow)
    }

    /** Clicks the slide in Review, and runs [block] once the composer is open. */
    private suspend fun withComposerOpen(block: suspend Scene.() -> Unit) = withStudio {
        runOnEdt { coordinator.inspectModeEnabled = true }
        automator.waitForIdle()
        automator.click(automator.waitForNode(tag = "ciacola-review-stage", timeout = 5.seconds))
        automator.waitForNode(tag = NOTE_TAG, timeout = 10.seconds)
        val composerWindow = awaitPopupWindow()
        automator.waitUntil(description = "the composer has the keyboard", timeout = 10.seconds) {
            val note = checkNotNull(automator.findOneByTestTag(NOTE_TAG))
            if (!composerWindow.isFocused) automator.focusWindow(note)
            composerWindow.isFocused && note.isFocused
        }
        block()
    }

    /** Shows a slide with two waiting comments, and a text field beside it, and runs [block]. */
    private suspend fun withStudio(block: suspend Scene.() -> Unit) {
        val scene = Scene(automatorRule.automator)
        val previousFlag = JewelFlags.useCustomPopupRenderer
        JewelFlags.useCustomPopupRenderer = true
        val root = Files.createTempDirectory("review-popup-click-outside")
        val store = ReviewCommentStore(storyboardDir = root.resolve(".storyboard"), workspaceRoot = root)
        // Far from each other and from the slide's centre, so no popup covers the next pin to click.
        store.submitComment(comment("rc-first", Offset(120f, 120f), "2026-12-01T10:00:00Z"), dispatchImmediate = false)
        store.submitComment(comment("rc-second", Offset(1700f, 950f), "2026-12-01T10:00:01Z"), dispatchImmediate = false)
        val exitRef = AtomicReference<(() -> Unit)?>()
        thread(name = "review-popup-click-outside", isDaemon = true) {
            application(exitProcessOnExit = false) {
                exitRef.set(::exitApplication)
                CiacolaJewelTheme(isDark = true) {
                    CiacolaJewelWindow(
                        onCloseRequest = ::exitApplication,
                        state = rememberWindowState(position = WindowPosition(80.dp, 60.dp), size = DpSize(1240.dp, 640.dp)),
                        title = "Popup click outside",
                    ) {
                        scene.windowRef.set(window)
                        CompositionLocalProvider(LocalAuthoringTextInputTracker provides scene.textInputs) {
                            StudioContent(scene, store)
                        }
                    }
                }
            }
        }
        try {
            with(scene) {
                automator.waitUntil(description = "window shown", timeout = 10.seconds) { windowRef.get()?.isShowing == true }
                automator.waitForNode(tag = "ciacola-review-stage", timeout = 10.seconds)
                automator.waitForNode(tag = "ciacola-review-pin-2", timeout = 10.seconds)
                block()
            }
        } finally {
            exitRef.get()?.invoke()
            JewelFlags.useCustomPopupRenderer = previousFlag
            store.close()
            root.toFile().deleteRecursively()
        }
    }

    @Composable
    private fun StudioContent(studio: Scene, store: ReviewCommentStore) {
        val deck = remember {
            Storyboard.build(title = "PopupClickOutside", decorator = studio.coordinator.stageDecorator) {
                scene(frames = listOf(0)) { StoryText("Slide 1") }
            }
        }
        val animatic = rememberAnimatic(storyboard = { deck })
        val reviewWindow = rememberSlideReviewWindow(animatic = animatic, store = store, stageCoordinator = studio.coordinator)
        reviewWindow.decorator.decorateInTheme(isDark = true) {
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxHeight()) { Easel(animatic) }
                // The inspector's side of the window, clear of the composer. The review bar is at its top.
                Box(Modifier.width(220.dp).fillMaxHeight().padding(16.dp), contentAlignment = Alignment.BottomStart) {
                    TextField(
                        state = studio.fieldState,
                        modifier = Modifier.trackAuthoringTextInputFocus().testTag(FIELD_TAG),
                    )
                }
            }
        }
    }

    private companion object {
        const val NOTE_TAG = "ciacola-review-note-input"
        const val FIELD_TAG = "inspector-field"

        fun comment(id: String, at: Offset, createdAt: String) = SlideReviewComment(
            id = id,
            sceneIndex = 0,
            frameIndex = 0,
            sceneCount = 1,
            frameCount = 1,
            sceneHeader = "SLIDE 1",
            stageX = at.x,
            stageY = at.y,
            target = ReviewTargetHit(kind = "Text", label = "Title", textSnippet = "Title"),
            note = "Note of $id",
            status = ReviewCommentStatus.Queued,
            createdAt = createdAt,
        )
    }
}
