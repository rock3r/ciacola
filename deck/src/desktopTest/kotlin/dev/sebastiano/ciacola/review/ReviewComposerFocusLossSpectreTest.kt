package dev.sebastiano.ciacola.review

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.bnorm.storyboard.text.Text as StoryText
import dev.sebastiano.ciacola.qa.defaultSpectreCaptureDir
import dev.sebastiano.ciacola.qa.qaAutomatorRule
import dev.sebastiano.ciacola.qa.runOnEdt
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.CiacolaJewelWindow
import dev.sebastiano.ciacola.ui.decorateInTheme
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.core.ComposeAutomator
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Window
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO
import javax.swing.JDialog
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.JewelFlags
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import org.junit.Rule

/**
 * The review composer stays open, with its note, when the Studio window loses focus: for example
 * when the user switches to another application and back.
 *
 * In the app, the composer is a Jewel popup in its own native window
 * (`JewelFlags.useCustomPopupRenderer`). Jewel closes such a popup when its window loses focus,
 * unless the popup turns off `dismissOnClickOutside`. Studio's in-canvas QA harness has no native
 * popups, so this test opens the review overlay in a window of its own, with a second window to take
 * the focus away.
 */
@OptIn(ExperimentalJewelApi::class)
class ReviewComposerFocusLossSpectreTest {

    @get:Rule
    val automatorRule = qaAutomatorRule()

    @Test
    fun theComposerSurvivesTheWindowLosingFocusAndClosesOnAClickInStudio(): Unit = runSpectreTest(timeout = 120.seconds) {
        val automator = automatorRule.automator
        val previousFlag = JewelFlags.useCustomPopupRenderer
        JewelFlags.useCustomPopupRenderer = true
        val root = Files.createTempDirectory("review-composer-focus-loss")
        val store = ReviewCommentStore(storyboardDir = root.resolve(".storyboard"), workspaceRoot = root)
        val coordinator = ReviewStageCoordinator()
        val studioWindowRef = AtomicReference<ComposeWindow?>()
        val otherWindowRef = AtomicReference<ComposeWindow?>()
        val exitRef = AtomicReference<(() -> Unit)?>()
        thread(name = "review-composer-focus-loss", isDaemon = true) {
            application(exitProcessOnExit = false) {
                exitRef.set(::exitApplication)
                CiacolaJewelTheme(isDark = true) {
                    CiacolaJewelWindow(
                        onCloseRequest = ::exitApplication,
                        state = rememberWindowState(position = WindowPosition(80.dp, 60.dp), size = DpSize(960.dp, 600.dp)),
                        title = "Composer focus loss: Studio",
                    ) {
                        studioWindowRef.set(window)
                        val deck = remember {
                            Storyboard.build(title = "ComposerFocusLoss") {
                                scene(frames = listOf(0)) { StoryText("Slide 1") }
                            }
                        }
                        val animatic = rememberAnimatic(storyboard = { deck })
                        val reviewWindow = rememberSlideReviewWindow(
                            animatic = animatic,
                            store = store,
                            stageCoordinator = coordinator,
                        )
                        reviewWindow.decorator.decorateInTheme(isDark = true) {
                            Box(Modifier.fillMaxSize().testTag("studio-content")) {
                                Easel(animatic)
                                // Somewhere in Studio, away from the composer, to click on.
                                Box(Modifier.align(Alignment.BottomStart).size(40.dp).testTag("studio-corner"))
                            }
                        }
                    }
                    CiacolaJewelWindow(
                        onCloseRequest = ::exitApplication,
                        state = rememberWindowState(position = WindowPosition(1100.dp, 60.dp), size = DpSize(360.dp, 240.dp)),
                        title = "Composer focus loss: another window",
                    ) {
                        otherWindowRef.set(window)
                        Box(Modifier.fillMaxSize().background(JewelTheme.globalColors.panelBackground)) {
                            Text("Another window", Modifier.padding(24.dp).testTag("other-window-content"))
                        }
                    }
                }
            }
        }
        try {
            automator.waitUntil(description = "windows shown", timeout = 10.seconds) {
                studioWindowRef.get()?.isShowing == true && otherWindowRef.get()?.isShowing == true
            }
            automator.waitForNode(tag = "studio-content", timeout = 10.seconds)
            runOnEdt { coordinator.pendingSelection = composerSelection }
            automator.waitForNode(tag = NOTE_TAG, timeout = 10.seconds)
            // The composer opens in a native dialog that the Studio window owns.
            var composerDialog: Window? = null
            automator.waitUntil(description = "composer dialog shown", timeout = 5.seconds) {
                composerDialog = studioWindowRef.get()?.ownedWindows?.firstOrNull { it is JDialog && it.isShowing }
                composerDialog != null
            }
            val popupWindow = checkNotNull(composerDialog)
            // Since Jewel 0.43 the composer's window never takes the keyboard: the Studio window keeps
            // it, and Jewel routes its keys to the composer. That is the window that loses focus when
            // the user switches away.
            val studioWindow = checkNotNull(studioWindowRef.get())
            val studioContent = automator.waitForNode(tag = "studio-content", timeout = 5.seconds)
            automator.waitUntil(description = "Studio window focused", timeout = 10.seconds) {
                if (!studioWindow.isFocused) automator.focusWindow(studioContent)
                studioWindow.isFocused
            }
            automator.waitUntil(description = "note focused", timeout = 10.seconds) { note(automator).isFocused }
            automator.typeText(DRAFT)
            automator.waitUntil(description = "note typed", timeout = 5.seconds) {
                note(automator).editableText == DRAFT
            }
            assertFalse(runOnEdt { popupWindow.isFocused }, "The composer window never takes the keyboard")

            // Another window takes the focus, as another application does after ⌘Tab.
            automator.focusWindow(automator.waitForNode(tag = "other-window-content", timeout = 5.seconds))
            automator.waitUntil(description = "other window focused", timeout = 5.seconds) {
                otherWindowRef.get()?.isFocused == true
            }
            assertFalse(runOnEdt { studioWindow.isFocused }, "The Studio window must have lost the focus")
            delay(500)
            automator.waitForIdle()

            assertNotNull(coordinator.pendingSelection, "The composer must stay open when its window loses focus")
            assertEquals(true, runOnEdt { popupWindow.isShowing }, "The composer window must stay on screen")
            assertEquals(DRAFT, note(automator).editableText, "The composer must keep its note")
            capture(automator, "review-composer-after-focus-loss.png")

            // Back in Studio, a click outside the composer still closes it and keeps the draft.
            val corner = automator.waitForNode(tag = "studio-corner", timeout = 5.seconds)
            automator.focusWindow(corner)
            delay(700)
            automator.click(corner)
            automator.waitUntil(description = "composer closed by the click outside", timeout = 5.seconds) {
                coordinator.pendingSelection == null
            }
            assertEquals(DRAFT, coordinator.composerDraftText, "Closing by a click outside keeps the draft")
        } finally {
            exitRef.get()?.invoke()
            JewelFlags.useCustomPopupRenderer = previousFlag
            store.close()
            root.toFile().deleteRecursively()
        }
    }

    private fun note(automator: ComposeAutomator): AutomatorNode = checkNotNull(automator.findOneByTestTag(NOTE_TAG))

    /** Saves the composer's own window when `CIACOLA_SPECTRE_CAPTURE_DIR` is set. */
    private suspend fun capture(automator: ComposeAutomator, name: String) {
        val dir = defaultSpectreCaptureDir() ?: return
        automator.waitForIdle()
        val popup = checkNotNull(automator.findOneByTestTag("ciacola-review-composer-popup"))
        ImageIO.write(automator.screenshot(popup), "png", File(dir, name))
    }

    private companion object {
        const val NOTE_TAG = "ciacola-review-note-input"
        const val DRAFT = "Tighten the headline kerning"

        val composerSelection = PendingReviewSelection(
            stageX = 720f,
            stageY = 270f,
            selectionBounds = null,
            target = ReviewTargetHit(kind = "Text", label = "Headline", textSnippet = "Specimen"),
            sceneHeader = "SLIDE 1",
            stageFormatSize = IntSize(1920, 1080),
            capturedBitmap = null,
        )
    }
}
