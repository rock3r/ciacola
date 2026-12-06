package dev.sebastiano.ciacola.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.overview.EaselOverview
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.buildFoundationTestStoryboard
import dev.sebastiano.ciacola.ui.decorateInTheme
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.junit.Rule

/** Holding Ctrl arms the comment pin only where the host allows it (not in Studio's Edit mode). */
@OptIn(ExperimentalTestApi::class)
class ReviewHoldToInspectGateTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private fun ctrlClickOnStage(allowed: Boolean, check: (ReviewStageCoordinator) -> Unit) =
        runComposeUiTest {
            val tempRoot = Files.createTempDirectory("ciacola-review-hold-gate")
            val storyboardDir = tempRoot.resolve(".storyboard").also { Files.createDirectories(it) }
            val store = reviewStores.track(ReviewCommentStore(storyboardDir = storyboardDir, workspaceRoot = tempRoot))
            lateinit var coordinator: ReviewStageCoordinator
            setContent {
                val stageCoordinator = rememberReviewStageCoordinator()
                stageCoordinator.holdToInspectAllowedProvider = { allowed }
                coordinator = stageCoordinator
                val deck = buildFoundationTestStoryboard(stageDecorator = stageCoordinator.stageDecorator)
                val animatic = rememberAnimatic(storyboard = { deck })
                val reviewWindow = rememberSlideReviewWindow(
                    animatic = animatic,
                    store = store,
                    stageCoordinator = stageCoordinator,
                )
                Box(Modifier.size(960.dp, 540.dp)) {
                    reviewWindow.decorator.decorateInTheme(isDark = true) {
                        EaselOverview(animatic) { Easel(animatic) }
                    }
                }
            }
            waitForIdle()
            val stage = onNodeWithTag("ciacola-review-stage", useUnmergedTree = true)
            stage.performKeyInput { keyDown(Key.CtrlLeft) }
            // Like SlideReviewSystemTest: macOS delivers ⌃-click as a secondary press with Ctrl held.
            stage.performMouseInput { click(position = Offset(300f, 240f), button = MouseButton.Secondary) }
            stage.performKeyInput { keyUp(Key.CtrlLeft) }
            waitForIdle()
            mainClock.advanceTimeBy(300)
            waitForIdle()
            // The composer opens after an async stage capture, so wait for it when it is expected.
            if (allowed) waitUntil(timeoutMillis = 5_000) { coordinator.pendingSelection != null }
            runOnIdle {
                assertFalse(coordinator.inspectModeEnabled)
                check(coordinator)
            }
        }

    @Test
    fun ctrlClickOpensTheComposerWhenHoldToInspectIsAllowed() {
        ctrlClickOnStage(allowed = true) { coordinator ->
            assertNotNull(coordinator.pendingSelection, "Ctrl+Click pins a comment outside editing modes")
        }
    }

    @Test
    fun ctrlClickDoesNotOpenTheComposerWhenTheHostIsEditing() {
        ctrlClickOnStage(allowed = false) { coordinator ->
            assertNull(coordinator.pendingSelection, "Ctrl+Click in Edit must not open the comment composer")
        }
    }
}
