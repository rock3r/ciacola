package dev.sebastiano.ciacola.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.rememberStudioShortcutHost
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlinx.coroutines.runBlocking
import org.junit.Rule

/** The question about discarding an unapplied comment goes away when the comment is applied meanwhile. */
@OptIn(ExperimentalTestApi::class)
class ReviewDiscardConfirmationTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private val root: Path = Files.createTempDirectory("ciacola-review-discard-")

    @AfterTest
    fun tearDown() {
        reviewStores.closeAll()
        root.toFile().deleteRecursively()
    }

    @Test
    fun applyingTheCommentClosesTheQuestionOnItsCard() = runComposeUiTest {
        val store = showPanel()
        askToDiscard("rc-1")

        runBlocking { store.markCommentAppliedAsync("rc-1") }
        waitForIdle()

        node("ciacola-review-card-discard-confirm-rc-1").assertDoesNotExist()
        node("ciacola-review-resolve-rc-1").assertExists()
        // The question had the keyboard. The list gets it back, as after Keep.
        node("ciacola-review-comments-list").assertIsFocused()
    }

    @Test
    fun applyingAnotherCommentKeepsTheQuestionAndTheKeyboard() = runComposeUiTest {
        val store = showPanel()
        askToDiscard("rc-1")

        runBlocking { store.markCommentAppliedAsync("rc-2") }
        waitForIdle()

        node("ciacola-review-resolve-rc-2").assertExists()
        node("ciacola-review-card-discard-confirm-rc-1").assertExists()
        node("ciacola-review-card-keep-rc-1").assertIsFocused()
    }

    @Test
    fun applyingTheCommentClosesTheQuestionInThePinPopup() = runComposeUiTest {
        var shown by mutableStateOf(comment("rc-1"))
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(600.dp, 400.dp)) {
                    AnchoredSelectedPinPopup(
                        comment = shown,
                        outerBoundsInRoot = null,
                        stageBoundsInRoot = null,
                        stageFormatSize = IntSize(1920, 1080),
                        onClose = {},
                        onDelete = {},
                        onRetry = {},
                    )
                }
            }
        }
        waitForIdle()
        node("ciacola-review-pin-more").performClick()
        waitForIdle()
        node("ciacola-review-pin-action-Discard").performClick()
        waitForIdle()
        node("ciacola-review-pin-discard-confirm").assertExists()

        // An agent that starts to work on it changes nothing about the question.
        runOnIdle { shown = shown.copy(status = ReviewCommentStatus.Applying) }
        waitForIdle()
        node("ciacola-review-pin-discard-confirm").assertExists()

        runOnIdle { shown = shown.copy(status = ReviewCommentStatus.Applied) }
        waitForIdle()
        node("ciacola-review-pin-discard-confirm").assertDoesNotExist()
        node("ciacola-review-pin-resolve").assertExists()
    }

    private fun ComposeUiTest.showPanel(): ReviewCommentStore {
        val store = reviewStores.track(
            ReviewCommentStore(
                storyboardDir = root.resolve("talk"),
                workspaceRoot = root,
                envProvider = { null },
                systemPropertyProvider = { null },
                useWatchService = false,
                configFile = root.resolve("config").resolve(ReviewCommentStore.CONFIG_FILE_NAME),
            ),
        )
        runBlocking {
            store.submitComment(comment("rc-1"), dispatchImmediate = false)
            store.submitComment(comment("rc-2"), dispatchImmediate = false)
        }
        val storyboard = Storyboard.build(title = "Deck") { scene(frames = listOf(0)) { Box(Modifier) } }
        setContent {
            val window = rememberSlideReviewWindow(
                animatic = rememberAnimatic(storyboard = { storyboard }),
                store = store,
                stageCoordinator = rememberReviewStageCoordinator(),
            )
            Box(rememberStudioShortcutHost().resolverRootModifier) {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(460.dp, 900.dp)) { window.Content() }
                }
            }
        }
        waitForIdle()
        return store
    }

    private fun ComposeUiTest.askToDiscard(id: String) {
        // A click makes the card the current one. Shift+F10 opens its menu.
        node("ciacola-review-card-$id").performClick()
        waitForIdle()
        node("ciacola-review-comments-list").performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.F10) } }
        waitForIdle()
        node("ciacola-review-card-menu-Discard-$id").performClick()
        waitForIdle()
        node("ciacola-review-card-discard-confirm-$id").assertExists()
        node("ciacola-review-card-keep-$id").assertIsFocused()
    }

    private fun ComposeUiTest.node(tag: String): SemanticsNodeInteraction = onNodeWithTag(tag, useUnmergedTree = true)

    private fun comment(id: String) = SlideReviewComment(
        id = id,
        sceneIndex = 0,
        frameIndex = 0,
        sceneCount = 1,
        frameCount = 1,
        stageX = 100f,
        stageY = 100f,
        target = ReviewTargetHit(kind = "Text", label = "Title"),
        note = "note $id",
        createdAt = "2026-12-28T00:00:00Z",
    )
}
