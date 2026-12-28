package dev.sebastiano.ciacola.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.ui.shortcut.StudioPopupShortcutRoot
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import org.junit.Rule

/** The open Review panel follows the deck: another deck opens, or a slide leaves the deck. */
@OptIn(ExperimentalTestApi::class)
class ReviewPanelDeckChangesTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private val root: Path = Files.createTempDirectory("ciacola-review-panel-deck-")
    private val coordinator = ReviewStageCoordinator()

    @AfterTest
    fun tearDown() {
        reviewStores.closeAll()
        root.toFile().deleteRecursively()
    }

    @Test
    fun anUnsavedConversationIdStaysOutOfTheNextDeck() = runComposeUiTest {
        val first = openStore("first")
        val second = openStore("second")
        var store by mutableStateOf(first)
        setContent { Panel(store, listOf("intro")) }
        waitForIdle()
        conversationIdField().performTextReplacement("first-deck-conversation")
        waitForIdle()

        runOnIdle { store = second }
        waitForIdle()

        val shown = conversationIdField().fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text
        assertEquals("", shown, "the second deck does not show the ID typed for the first one")
        conversationIdField().performClick()
        conversationIdField().performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("", second.config.conversationId, "nor saves it")
    }

    @Test
    fun goToSlideIsOffWhileTheDeckDoesNotShowTheSlide() = runComposeUiTest {
        val store = openStore("talk")
        runBlocking { store.submitComment(comment("rc-1", slideId = "end"), dispatchImmediate = false) }
        var slideIds by mutableStateOf(listOf("intro", "end"))
        setContent { Panel(store, slideIds) }
        waitForIdle()
        val goToSlide = onNodeWithTag("ciacola-review-jump-rc-1", useUnmergedTree = true)
        goToSlide.assertIsEnabled()

        runOnIdle { slideIds = listOf("intro") }
        waitForIdle()
        goToSlide.assertIsNotEnabled()

        // Undo brings the slide back.
        runOnIdle { slideIds = listOf("intro", "end") }
        waitForIdle()
        goToSlide.assertIsEnabled()
    }

    @Composable
    private fun Panel(store: ReviewCommentStore, slideIds: List<String>) {
        val board = remember(store, slideIds) {
            Storyboard.build(title = "Deck") { slideIds.forEach { _ -> scene(frames = listOf(0)) {} } }
        }
        val window = rememberSlideReviewWindow(
            animatic = rememberAnimatic(storyboard = { board }),
            store = store,
            stageCoordinator = coordinator,
            slideIdProvider = { slideIds.getOrNull(it) },
        )
        StudioPopupShortcutRoot(Modifier.size(460.dp, 800.dp)) {
            Box(Modifier.size(460.dp, 800.dp)) { window.Content() }
        }
    }

    /** The Conversation ID field. It opens the agent settings first when they are closed. */
    private fun ComposeUiTest.conversationIdField(): SemanticsNodeInteraction {
        val tag = "ciacola-review-panel-conv-id-input"
        if (onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()) {
            onNodeWithTag("ciacola-review-agent-config-toggle").performClick()
            waitForIdle()
        }
        return onNodeWithTag(tag)
    }

    private fun openStore(deck: String) = reviewStores.track(
        ReviewCommentStore(
            storyboardDir = root.resolve(deck),
            workspaceRoot = root,
            envProvider = { null },
            systemPropertyProvider = { null },
            useWatchService = false,
            configFile = root.resolve("config-$deck").resolve(ReviewCommentStore.CONFIG_FILE_NAME),
        ),
    )

    private fun comment(id: String, slideId: String) = SlideReviewComment(
        id = id,
        sceneIndex = 1,
        frameIndex = 0,
        sceneCount = 2,
        frameCount = 1,
        stageX = 100f,
        stageY = 100f,
        target = ReviewTargetHit(kind = "Text", label = "Title"),
        note = "note $id",
        createdAt = "2026-12-28T00:00:00Z",
        slideId = slideId,
    )
}
