package dev.sebastiano.ciacola.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.rememberStudioShortcutHost
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule

/**
 * Jewel speed search in the Review panel's comments list (#240): typing while the list has focus
 * filters the comments to those whose note matches and highlights the matches, and the first Esc
 * clears the search.
 */
@OptIn(ExperimentalTestApi::class)
class ReviewCommentSpeedSearchTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private fun comment(id: String, note: String, createdAt: String) = SlideReviewComment(
        id = id,
        sceneIndex = 0,
        frameIndex = 0,
        sceneCount = 1,
        frameCount = 1,
        sceneTitle = "Slide One",
        stageX = 100f,
        stageY = 100f,
        target = ReviewTargetHit(kind = "Text", label = "Headline", textSnippet = "", bounds = null),
        note = note,
        status = ReviewCommentStatus.Queued,
        createdAt = createdAt,
    )

    private fun ComposeUiTest.showPanel() {
        val dir = Files.createTempDirectory("ciacola-review-speed-search-")
        val store = reviewStores.track(
            ReviewCommentStore(
                storyboardDir = Files.createDirectories(dir.resolve(".storyboard")),
                workspaceRoot = dir,
                defaultDeckId = "test-deck",
                envProvider = { null },
                systemPropertyProvider = { null },
            ),
        )
        runBlocking {
            store.submitComment(comment("rc-headline", "Make the headline bigger", "2026-12-01T10:00:00Z"), dispatchImmediate = false)
            store.submitComment(comment("rc-chart", "Fix the chart colours", "2026-12-01T10:00:01Z"), dispatchImmediate = false)
            store.submitComment(comment("rc-footer", "Align the footer", "2026-12-01T10:00:02Z"), dispatchImmediate = false)
        }
        setContent {
            val coordinator = rememberReviewStageCoordinator()
            val storyboard = Storyboard.build(title = "ReviewSpeedSearch") {
                scene(frames = listOf(0)) { Box(Modifier) }
            }
            val animatic = rememberAnimatic(storyboard = { storyboard })
            val window = rememberSlideReviewWindow(animatic = animatic, store = store, stageCoordinator = coordinator)
                .also { it.visible = true }
            // A window's shortcut host: the speed search claims typed keys through it.
            Box(Modifier.then(rememberStudioShortcutHost().resolverRootModifier)) {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(460.dp, 900.dp)) { window.Content() }
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.list(): SemanticsNodeInteraction =
        onNodeWithTag("ciacola-review-comments-list", useUnmergedTree = true)

    private fun ComposeUiTest.press(vararg keys: Long) {
        list().performKeyInput { keys.forEach { pressKey(Key(it)) } }
        waitForIdle()
    }

    /** A click on a card gives the list focus; the list is not a Tab stop of its own. */
    private fun ComposeUiTest.focusListByClick() {
        card("rc-headline").performClick()
        waitForIdle()
    }

    private fun ComposeUiTest.card(id: String): SemanticsNodeInteraction =
        onNodeWithTag("ciacola-review-card-$id", useUnmergedTree = true)

    private fun ComposeUiTest.noteHasHighlight(id: String): Boolean {
        val texts = onNodeWithTag("ciacola-review-card-note-$id", useUnmergedTree = true)
            .fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text).orEmpty()
        return texts.any { it.spanStyles.isNotEmpty() }
    }

    @Test
    fun `typing filters and highlights the comments and Esc clears the search`() = runComposeUiTest {
        showPanel()
        focusListByClick()
        onNodeWithTag("SpeedSearchArea.Input", useUnmergedTree = true).assertDoesNotExist()

        onNodeWithText("Slide comments (3)", useUnmergedTree = true).assertExists()
        press(Key.C.keyCode, Key.H.keyCode, Key.A.keyCode, Key.R.keyCode, Key.T.keyCode)
        onNodeWithTag("SpeedSearchArea.Input", useUnmergedTree = true).assertExists()
        // The search field takes the header's row (the header draws nothing while it shows), and
        // it does not reach down over the first card.
        val header = onNodeWithTag("ciacola-review-comments-header", useUnmergedTree = true).getBoundsInRoot()
        val field = onNodeWithTag("SpeedSearchArea.Input", useUnmergedTree = true).getBoundsInRoot()
        val firstCard = card("rc-chart").getBoundsInRoot()
        assertTrue(field.top >= header.top - 1.dp && field.bottom <= firstCard.top + 1.dp, "field $field, header $header, card $firstCard")
        card("rc-chart").assertExists()
        card("rc-headline").assertDoesNotExist()
        card("rc-footer").assertDoesNotExist()
        assertTrue(noteHasHighlight("rc-chart"), "the matching part of the note is highlighted")

        press(Key.Escape.keyCode)
        onNodeWithTag("SpeedSearchArea.Input", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText("Slide comments (3)", useUnmergedTree = true).assertExists()
        for (id in listOf("rc-headline", "rc-chart", "rc-footer")) {
            card(id).assertExists()
            assertTrue(!noteHasHighlight(id), "no highlight once the search is cleared")
        }
    }

    @Test
    fun `a search with no match shows that no comment matches`() = runComposeUiTest {
        showPanel()
        focusListByClick()
        press(Key.Q.keyCode, Key.Q.keyCode, Key.Q.keyCode)
        onNodeWithTag("ciacola-review-comments-no-match", useUnmergedTree = true).assertExists()
        card("rc-chart").assertDoesNotExist()
        press(Key.Escape.keyCode)
        onNodeWithTag("ciacola-review-comments-no-match", useUnmergedTree = true).assertDoesNotExist()
        card("rc-chart").assertExists()
    }

    @Test
    fun `a click on a card gives the list focus, so typing next searches`() = runComposeUiTest {
        showPanel()
        card("rc-footer").performClick()
        waitForIdle()
        press(Key.F.keyCode, Key.O.keyCode, Key.O.keyCode)
        card("rc-footer").assertExists()
        card("rc-chart").assertDoesNotExist()
        assertTrue(noteHasHighlight("rc-footer"))
    }
}
