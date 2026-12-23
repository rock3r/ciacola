package dev.sebastiano.ciacola.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.SceneFormat
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.bnorm.storyboard.text.Text
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.decorateInTheme
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule

/** What the review stage remembers between input events: the held Ctrl key and the size of the slide. */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class ReviewStageInputStateTest {

    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private class TestWindowInfo : WindowInfo {
        override var isWindowFocused: Boolean by mutableStateOf(true)
    }

    @Test
    fun `Ctrl held while another window takes the keyboard is not held any more`() = runComposeUiTest {
        val root = Files.createTempDirectory("ciacola-review-ctrl-focus-")
        val store = reviewStores.track(
            ReviewCommentStore(storyboardDir = root.resolve(".storyboard"), workspaceRoot = root, useWatchService = false),
        )
        val coordinator = ReviewStageCoordinator()
        val windowInfo = TestWindowInfo()
        setContent {
            val deck = remember {
                Storyboard.build(title = "Ctrl", decorator = coordinator.stageDecorator) {
                    scene(frames = listOf(0)) { Text("Slide 1") }
                }
            }
            val animatic = rememberAnimatic(storyboard = { deck })
            val window = rememberSlideReviewWindow(animatic = animatic, store = store, stageCoordinator = coordinator)
            CompositionLocalProvider(LocalWindowInfo provides windowInfo) {
                Box(Modifier.size(960.dp, 540.dp).testTag("host")) {
                    window.decorator.decorateInTheme(isDark = true) { Easel(animatic) }
                }
            }
        }
        waitForIdle()
        val stage = onNodeWithTag("ciacola-review-stage", useUnmergedTree = true)
        stage.requestFocus()
        waitForIdle()
        stage.performKeyPress(KeyEvent(Key.CtrlLeft, KeyEventType.KeyDown))
        waitForIdle()
        runOnIdle { assertTrue(coordinator.isCtrlKeyHeld, "holding Ctrl arms the comment pin") }

        // The other window gets the key up, so this one never sees it.
        runOnIdle { windowInfo.isWindowFocused = false }
        waitForIdle()
        runOnIdle { windowInfo.isWindowFocused = true }
        waitForIdle()
        // No click here: a test click carries every key that had no key up, unlike a click in a real window.
        runOnIdle { assertFalse(coordinator.isCtrlKeyHeld, "the hold ends with the window's focus") }
    }

    @Test
    fun `a comment lands under the pointer after the stage gets larger`() = runComposeUiTest {
        val coordinator = ReviewStageCoordinator().apply { inspectModeEnabled = true }
        var stageSize by mutableStateOf(IntSize(1920, 1080))
        setContent {
            val size = stageSize
            val deck = remember(size) {
                Storyboard.build(title = "Size", format = SceneFormat(size, Density(2f)), decorator = coordinator.stageDecorator) {
                    scene(frames = listOf(0)) { Text("Slide 1") }
                }
            }
            val animatic = rememberAnimatic(storyboard = { deck })
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp).testTag("host")) { Easel(animatic) }
            }
        }
        waitForIdle()
        // The pointer has been over the slide before the deck changes, as in use.
        onNodeWithTag("host").performMouseInput { moveTo(Offset(100f, 100f)) }
        waitForIdle()

        // The deck file is saved with a larger stage, and the window shows it at the same place.
        runOnIdle { stageSize = IntSize(3840, 2160) }
        waitForIdle()
        onNodeWithTag("host").performMouseInput { click(Offset(720f, 405f)) }
        // The composer opens after an async stage capture.
        waitUntil(timeoutMillis = 5_000) { coordinator.pendingSelection != null }
        runOnIdle {
            val pending = coordinator.pendingSelection!!
            assertEquals(IntSize(3840, 2160), pending.stageFormatSize)
            assertEquals(2880f, pending.stageX, absoluteTolerance = 8f)
            assertEquals(1620f, pending.stageY, absoluteTolerance = 8f)
        }
    }
}
