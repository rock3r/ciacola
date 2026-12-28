package dev.sebastiano.ciacola.review

import androidx.compose.foundation.layout.Box
import kotlin.test.assertEquals
import dev.bnorm.storyboard.easel.Animatic
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.onAllNodesWithTag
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

    private var animatic: Animatic? = null

    private fun comment(id: String, note: String, createdAt: String, scene: Int) = SlideReviewComment(
        id = id,
        sceneIndex = scene,
        frameIndex = 0,
        sceneCount = 3,
        frameCount = 1,
        sceneTitle = "Slide One",
        stageX = 100f,
        stageY = 100f,
        target = ReviewTargetHit(kind = "Text", label = "Headline", textSnippet = "", bounds = null),
        note = note,
        status = ReviewCommentStatus.Queued,
        createdAt = createdAt,
    )

    private fun ComposeUiTest.showPanel(chartNote: String = "Fix the chart colours") {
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
            store.submitComment(comment("rc-headline", "Make the headline bigger", "2026-12-01T10:00:00Z", scene = 0), dispatchImmediate = false)
            store.submitComment(comment("rc-chart", chartNote, "2026-12-01T10:00:01Z", scene = 1), dispatchImmediate = false)
            store.submitComment(comment("rc-footer", "Align the footer", "2026-12-01T10:00:02Z", scene = 2), dispatchImmediate = false)
        }
        setContent {
            val coordinator = rememberReviewStageCoordinator()
            val storyboard = Storyboard.build(title = "ReviewSpeedSearch") {
                repeat(3) { scene(frames = listOf(0)) { Box(Modifier) } }
            }
            val animatic = rememberAnimatic(storyboard = { storyboard })
            this@ReviewCommentSpeedSearchTest.animatic = animatic
            val window = rememberSlideReviewWindow(animatic = animatic, store = store, stageCoordinator = coordinator)
                .also { it.visible = true }
            // A window's shortcut host: the speed search claims typed keys through it.
            Box(Modifier.then(rememberStudioShortcutHost().resolverRootModifier)) {
                CiacolaJewelTheme(isDark = true) {
                    Column {
                        // A Tab stop before the panel, to count Tab presses from.
                        Box(Modifier.size(10.dp).focusable().testTag("before-panel"))
                        Box(Modifier.size(460.dp, 900.dp)) { window.Content() }
                    }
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

    /** A click on a card gives the list focus and makes that card the current one. */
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
    fun `a search without accents finds and highlights a note with them`() = runComposeUiTest {
        showPanel(chartNote = "Perché è rosso?")
        focusListByClick()
        press(Key.P.keyCode, Key.E.keyCode, Key.R.keyCode, Key.C.keyCode, Key.H.keyCode, Key.E.keyCode)
        card("rc-chart").assertExists()
        card("rc-footer").assertDoesNotExist()
        assertTrue(noteHasHighlight("rc-chart"))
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

    private fun ComposeUiTest.currentComment(): String? =
        list().fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

    private fun ComposeUiTest.currentScene(): Int = runOnIdle { animatic!!.currentIndex.sceneIndex }

    @Test
    fun `the arrows, Home and End move the current comment and Enter goes to its slide`() = runComposeUiTest {
        showPanel()
        focusListByClick()
        assertEquals("Comment 1, slide 1, 1 of 3", currentComment())

        press(Key.DirectionDown.keyCode)
        assertEquals("Comment 2, slide 2, 2 of 3", currentComment())
        press(Key.MoveEnd.keyCode)
        assertEquals("Comment 3, slide 3, 3 of 3", currentComment())
        press(Key.DirectionDown.keyCode)
        assertEquals("Comment 3, slide 3, 3 of 3", currentComment(), "Down stops at the last comment")
        press(Key.MoveHome.keyCode)
        assertEquals("Comment 1, slide 1, 1 of 3", currentComment())

        press(Key.DirectionDown.keyCode, Key.Enter.keyCode)
        assertEquals(1, currentScene(), "Enter goes to the current comment's slide, as a click does")
        list().assertIsFocused()
    }

    @Test
    fun `after a search the first match is current, so Enter opens it at once`() = runComposeUiTest {
        showPanel()
        focusListByClick()
        press(Key.F.keyCode, Key.O.keyCode, Key.O.keyCode)
        assertEquals("Comment 3, slide 3, 1 of 1", currentComment())
        press(Key.Enter.keyCode)
        assertEquals(2, currentScene())
    }

    @Test
    fun `the list is one Tab stop and its card buttons are not Tab stops`() = runComposeUiTest {
        showPanel()
        onNodeWithTag("before-panel").requestFocus()
        waitForIdle()
        // Tab until the list has focus: no card button may take focus on the way.
        val cardButtons = listOf("rc-headline", "rc-chart", "rc-footer").flatMap { id ->
            listOf("ciacola-review-jump-$id", "ciacola-review-copy-prompt-$id", "ciacola-review-pin-more-$id")
        }
        var presses = 0
        while (list().fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused) != true && presses < 20) {
            onRoot().performKeyInput { pressKey(Key.Tab) }
            waitForIdle()
            presses++
            for (tag in cardButtons) onNodeWithTag(tag, useUnmergedTree = true).assertIsNotFocused()
        }
        list().assertIsFocused()
        // One more Tab leaves the list without stopping on any card button.
        onRoot().performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        list().assertIsNotFocused()
        for (tag in cardButtons) onNodeWithTag(tag, useUnmergedTree = true).assertIsNotFocused()
        // Shift+Tab comes straight back to the list.
        onRoot().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
        waitForIdle()
        list().assertIsFocused()
    }

    @Test
    fun `Shift+F10 opens the current card's menu with every card action`() = runComposeUiTest {
        showPanel()
        focusListByClick()
        press(Key.DirectionDown.keyCode)
        list().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.F10) } }
        waitForIdle()
        onNodeWithTag("ciacola-review-card-menu-jump-rc-chart", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-review-card-menu-copy-rc-chart", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-review-card-menu-MarkApplied-rc-chart", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-review-card-menu-Discard-rc-chart", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-review-card-menu-jump-rc-headline", useUnmergedTree = true).assertDoesNotExist()
    }

    /** Opens the Discard confirmation of the second card from its Shift+F10 menu. */
    private fun ComposeUiTest.openDiscardConfirmation() {
        focusListByClick()
        press(Key.DirectionDown.keyCode)
        list().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.F10) } }
        waitForIdle()
        onNodeWithTag("ciacola-review-card-menu-Discard-rc-chart", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-review-card-keep-rc-chart", useUnmergedTree = true).assertIsFocused()
    }

    private fun ComposeUiTest.pressOn(tag: String, key: Key) {
        onNodeWithTag(tag, useUnmergedTree = true).performKeyInput { pressKey(key) }
        waitForIdle()
    }

    /** The store deletes a comment on its own thread, so [waitForIdle] alone can return too early. */
    private fun ComposeUiTest.waitUntilCardIsGone(id: String) {
        waitUntil("the card of $id is gone", timeoutMillis = 5_000) {
            onAllNodesWithTag("ciacola-review-card-$id", useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun `Enter on Keep keeps the comment and does not go to its slide`() = runComposeUiTest {
        showPanel()
        openDiscardConfirmation()
        pressOn("ciacola-review-card-keep-rc-chart", Key.Enter)
        onNodeWithTag("ciacola-review-card-keep-rc-chart", useUnmergedTree = true).assertDoesNotExist()
        card("rc-chart").assertExists()
        assertEquals(0, currentScene(), "the list did not take Enter from the button")
        list().assertIsFocused()
    }

    @Test
    fun `Enter on Discard discards the comment`() = runComposeUiTest {
        showPanel()
        openDiscardConfirmation()
        onRoot().performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        onNodeWithTag("ciacola-review-card-confirm-discard-rc-chart", useUnmergedTree = true).assertIsFocused()
        pressOn("ciacola-review-card-confirm-discard-rc-chart", Key.Enter)
        waitUntilCardIsGone("rc-chart")
        card("rc-headline").assertExists()
        assertEquals(0, currentScene(), "the list did not take Enter from the button")
    }

    @Test
    fun `Space on Discard discards the comment and does not start a search`() = runComposeUiTest {
        showPanel()
        openDiscardConfirmation()
        onRoot().performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        pressOn("ciacola-review-card-confirm-discard-rc-chart", Key.Spacebar)
        waitUntilCardIsGone("rc-chart")
        onNodeWithTag("SpeedSearchArea.Input", useUnmergedTree = true).assertDoesNotExist()
        assertEquals(0, currentScene())
    }
}
