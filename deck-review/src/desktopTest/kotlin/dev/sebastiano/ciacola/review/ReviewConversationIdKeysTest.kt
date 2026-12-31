package dev.sebastiano.ciacola.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.StudioPopupShortcutRoot
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule

/** Enter saves a typed agent conversation ID, in the Review panel and in the comment composer. */
@OptIn(ExperimentalTestApi::class)
class ReviewConversationIdKeysTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private val root: Path = Files.createTempDirectory("ciacola-review-conversation-keys-")

    @AfterTest
    fun tearDown() {
        reviewStores.closeAll()
        root.toFile().deleteRecursively()
    }

    @Test
    fun enterSavesTheIdInThePanelAndEscPutsItBack() = runComposeUiTest {
        val store = store(env = mapOf("AGENT_CONVERSATION_ID" to "detected"))
        val storyboard = Storyboard.build(title = "Deck") { scene(frames = listOf(0)) { Box(Modifier) } }
        setContent {
            val window = rememberSlideReviewWindow(
                animatic = rememberAnimatic(storyboard = { storyboard }),
                store = store,
                stageCoordinator = rememberReviewStageCoordinator(),
            ).also { it.visible = true }
            CiacolaJewelTheme(isDark = true) {
                StudioPopupShortcutRoot(Modifier.size(460.dp, 800.dp)) { window.Content() }
            }
        }
        onNodeWithTag("ciacola-review-agent-config-toggle").performClick()
        val field = onNodeWithTag("ciacola-review-panel-conv-id-input")
        field.performClick()

        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("", store.config.conversationId, "a detected ID that nobody typed is not saved")

        field.performTextReplacement(" typed ")
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("typed", store.config.conversationId)

        field.performTextReplacement("dropped")
        field.performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        field.assertTextEquals("typed")
        assertEquals("typed", store.config.conversationId, "Esc saves nothing")
    }

    @Test
    fun enterSavesTheIdInTheComposerAndGoesBackToTheNote() = runComposeUiTest {
        val agent = root.resolve("agent.sh").apply {
            writeText("#!/bin/sh\nexit 0\n")
            toFile().setExecutable(true)
        }
        val store = store(env = mapOf("CIACOLA_AGENTAPI_BIN" to agent.toString()))
        val submitted = mutableListOf<SlideReviewComment>()
        val pending = PendingReviewSelection(
            stageX = 100f,
            stageY = 100f,
            selectionBounds = null,
            target = ReviewTargetHit(kind = "Text", label = "Title"),
            sceneHeader = "",
            stageFormatSize = IntSize(1280, 720),
            capturedBitmap = null,
        )
        setContent {
            val note = rememberTextFieldState("Bigger")
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) {
                    AnchoredCommentComposerPopup(
                        pending = pending,
                        store = store,
                        themePresetName = "Dark",
                        outerBoundsInRoot = Rect(0f, 0f, 960f, 540f),
                        stageBoundsInRoot = Rect(0f, 0f, 960f, 540f),
                        noteState = note,
                        onDismiss = {},
                        onSubmit = { comment, _, _ -> submitted += comment },
                    )
                }
            }
        }
        // The store finds the agent on its own thread. The test can see that before Compose is told
        // about it, so wait for the field that it shows.
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag("ciacola-review-conv-id-input").fetchSemanticsNodes().isNotEmpty()
        }
        val field = onNodeWithTag("ciacola-review-conv-id-input")
        field.performClick()
        field.performTextReplacement(" typed ")
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()

        assertEquals("typed", store.config.conversationId)
        // The saved ID hides the field, so the keyboard goes back to the note.
        onNodeWithTag("ciacola-review-note-input").assertIsFocused()
        assertTrue(submitted.isEmpty(), "Enter does not send the comment")
    }

    @Test
    fun anOpenComposerDoesNotPutBackTheIdFromBeforeAChange() = runComposeUiTest {
        val store = store(env = emptyMap())
        store.saveConfig(store.config.copy(conversationId = "old"))
        val submitted = mutableListOf<SlideReviewComment>()
        val pending = PendingReviewSelection(
            stageX = 100f,
            stageY = 100f,
            selectionBounds = null,
            target = ReviewTargetHit(kind = "Text", label = "Title"),
            sceneHeader = "",
            stageFormatSize = IntSize(1280, 720),
            capturedBitmap = null,
        )
        setContent {
            val note = rememberTextFieldState("Bigger")
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) {
                    AnchoredCommentComposerPopup(
                        pending = pending,
                        store = store,
                        themePresetName = "Dark",
                        outerBoundsInRoot = Rect(0f, 0f, 960f, 540f),
                        stageBoundsInRoot = Rect(0f, 0f, 960f, 540f),
                        noteState = note,
                        onDismiss = {},
                        onSubmit = { comment, _, _ -> submitted += comment },
                    )
                }
            }
        }
        waitForIdle()

        // What Save in the Review window does while the composer is open.
        runOnIdle { store.saveConfig(store.config.copy(conversationId = "new")) }
        waitForIdle()
        onNodeWithTag("ciacola-review-queue-button").performClick()
        waitForIdle()

        assertEquals(1, submitted.size)
        assertEquals("new", store.config.conversationId)
    }

    private fun store(env: Map<String, String>) = reviewStores.track(
        ReviewCommentStore(
            storyboardDir = root.resolve("talk"),
            workspaceRoot = root,
            envProvider = env::get,
            systemPropertyProvider = { null },
            useWatchService = false,
            configFile = root.resolve("config").resolve(ReviewCommentStore.CONFIG_FILE_NAME),
        ),
    )
}
