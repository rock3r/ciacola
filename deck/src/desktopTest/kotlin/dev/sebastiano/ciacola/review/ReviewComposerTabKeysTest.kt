package dev.sebastiano.ciacola.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.overview.EaselOverview
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.buildFoundationTestStoryboard
import dev.sebastiano.ciacola.studio.setKeymapContent
import dev.sebastiano.ciacola.ui.decorateInTheme
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Rule

/** The Ask Agent composer's note follows the Tab rule of #513: Tab reaches Queue and Send, ⌥Tab types a tab. */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
class ReviewComposerTabKeysTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    @Test
    fun tabLeavesTheNoteForTheButtonsAndTheTabCharacterKeyTypesATab() = runComposeUiTest {
        val tempRoot = Files.createTempDirectory("ciacola-review-tab-keys")
        val storyboardDir = Files.createDirectories(tempRoot.resolve(".storyboard"))
        val store = reviewStores.track(ReviewCommentStore(storyboardDir = storyboardDir, workspaceRoot = tempRoot))
        store.saveConfig(ReviewConfig(conversationId = "conv-tab-keys"))
        lateinit var coordinator: ReviewStageCoordinator
        setKeymapContent {
            coordinator = rememberReviewStageCoordinator()
            val deck = buildFoundationTestStoryboard(stageDecorator = coordinator.stageDecorator)
            val animatic = rememberAnimatic(storyboard = { deck })
            val reviewWindow = rememberSlideReviewWindow(animatic = animatic, store = store, stageCoordinator = coordinator)
            Box(Modifier.size(960.dp, 540.dp)) {
                reviewWindow.decorator.decorateInTheme(isDark = true) {
                    EaselOverview(animatic) { Easel(animatic) }
                }
            }
        }
        waitForIdle()
        runOnIdle { coordinator.inspectModeEnabled = true }
        waitForIdle()
        onNodeWithTag("ciacola-review-stage", useUnmergedTree = true).performMouseInput { click(Offset(300f, 240f)) }
        waitForIdle()
        mainClock.advanceTimeBy(250)
        waitForIdle()
        assertNotNull(coordinator.pendingSelection, "Precondition: the composer is open")

        val note = onNodeWithTag("ciacola-review-note-input")
        note.performTextInput("Fix it")
        waitForIdle()

        // The tab-character key: ⌥Tab on macOS, Ctrl+Tab elsewhere, from the keymap.
        val stroke = assertNotNull(StudioKeymap.Default.strokeFor(StudioActions.InsertTabCharacter))
        val modifier = if (stroke.alt) Key.AltLeft else Key.CtrlLeft
        note.performKeyInput { withKeyDown(modifier) { pressKey(Key.Tab) } }
        waitForIdle()
        assertEquals("Fix it\t", noteText(), "the tab-character key types a tab")

        note.performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        assertEquals("Fix it\t", noteText(), "Tab does not type into the note")
        val focused = onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true), useUnmergedTree = true)
            .fetchSemanticsNodes()
        assertTrue(focused.none { it.config.getOrNull(SemanticsProperties.TestTag) == "ciacola-review-note-input" }, "Tab leaves the note")

        // Tab on, until Queue or Send has focus: both buttons are Tab stops.
        val buttons = setOf("ciacola-review-queue-button", "ciacola-review-send-button")
        var reached = focusedTag() in buttons
        repeat(4) {
            if (!reached) {
                onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true), useUnmergedTree = true)[0]
                    .performKeyInput { pressKey(Key.Tab) }
                waitForIdle()
                reached = focusedTag() in buttons
            }
        }
        assertTrue(reached, "Tab reaches Queue or Send, focused: ${focusedTag()}")
    }

    private fun androidx.compose.ui.test.ComposeUiTest.noteText(): String =
        onNodeWithTag("ciacola-review-note-input").fetchSemanticsNode()
            .config[SemanticsProperties.EditableText].let(AnnotatedString::text)

    private fun androidx.compose.ui.test.ComposeUiTest.focusedTag(): String? =
        onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .firstNotNullOfOrNull { node ->
                generateSequence(node) { it.parent }.firstNotNullOfOrNull { it.config.getOrNull(SemanticsProperties.TestTag) }
            }
}
