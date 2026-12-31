package dev.sebastiano.ciacola.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.ui.decorateInTheme
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule

/** A Conversation ID that is typed in the comment composer but not saved is still there in the next composer. */
@OptIn(ExperimentalTestApi::class)
class ReviewComposerConversationIdDraftTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private val root: Path = Files.createTempDirectory("ciacola-review-composer-conversation-")
    private val coordinator = ReviewStageCoordinator()

    @AfterTest
    fun tearDown() {
        reviewStores.closeAll()
        root.toFile().deleteRecursively()
    }

    @Test
    fun aTypedIdComesBackWithTheComposerAndIsStillNotSaved() = runComposeUiTest {
        val store = showDeck()
        openComposer()
        assertEquals("", shownId())
        onNodeWithTag(FIELD).performTextReplacement("typed")
        waitForIdle()

        closeComposer()
        openComposer()

        assertEquals("typed", shownId())
        assertEquals("", store.config.conversationId)
    }

    @Test
    fun anIdSavedInTheMeantimeWins() = runComposeUiTest {
        val store = showDeck()
        openComposer()
        onNodeWithTag(FIELD).performTextReplacement("typed")
        waitForIdle()
        closeComposer()

        runOnIdle { store.saveConfig(store.config.copy(conversationId = "newer")) }
        openComposer()
        onNodeWithTag(FIELD).assertDoesNotExist()
        closeComposer()

        // Without a known ID the field is back, but not the text from before the newer ID.
        runOnIdle { store.saveConfig(store.config.copy(conversationId = "")) }
        openComposer()
        assertEquals("", shownId())
    }

    @Test
    fun anIdThatWasSavedWithACommentDoesNotComeBack() = runComposeUiTest {
        val store = showDeck()
        openComposer()
        onNodeWithTag(FIELD).performTextReplacement("typed")
        onNodeWithTag("ciacola-review-note-input").performTextReplacement("Bigger")
        waitForIdle()
        onNodeWithTag("ciacola-review-queue-button").performClick()
        waitUntil(timeoutMillis = 10_000) { store.comments.size == 1 }
        waitForIdle()
        assertEquals("typed", store.config.conversationId)

        runOnIdle { store.saveConfig(store.config.copy(conversationId = "")) }
        openComposer()

        assertEquals("", shownId())
    }

    private fun ComposeUiTest.showDeck(): ReviewCommentStore {
        // The field only shows when Studio can send comments to an agent.
        val agent = root.resolve("agent.sh").apply {
            writeText("#!/bin/sh\nexit 0\n")
            toFile().setExecutable(true)
        }
        val store = reviewStores.track(
            ReviewCommentStore(
                storyboardDir = root.resolve("talk"),
                workspaceRoot = root,
                envProvider = mapOf("CIACOLA_AGENTAPI_BIN" to agent.toString())::get,
                systemPropertyProvider = { null },
                useWatchService = false,
                configFile = root.resolve("config").resolve(ReviewCommentStore.CONFIG_FILE_NAME),
            ),
        )
        val storyboard = Storyboard.build(title = "Deck") { scene(frames = listOf(0)) { Box(Modifier) } }
        setContent {
            val animatic = rememberAnimatic(storyboard = { storyboard })
            val window = rememberSlideReviewWindow(animatic = animatic, store = store, stageCoordinator = coordinator)
            Box(Modifier.size(960.dp, 540.dp)) {
                window.decorator.decorateInTheme(isDark = true) { Easel(animatic) }
            }
        }
        waitUntil(timeoutMillis = 10_000) { store.agentPushAvailable() }
        waitForIdle()
        return store
    }

    private fun ComposeUiTest.openComposer() {
        runOnIdle {
            coordinator.pendingSelection = PendingReviewSelection(
                stageX = 100f,
                stageY = 100f,
                selectionBounds = null,
                target = ReviewTargetHit(kind = "Text", label = "Title"),
                sceneHeader = "",
                stageFormatSize = IntSize(1920, 1080),
                capturedBitmap = null,
            )
        }
        waitForIdle()
        onNodeWithTag("ciacola-review-note-input").assertExists()
    }

    private fun ComposeUiTest.closeComposer() {
        runOnIdle { coordinator.dismissActivePopups() }
        waitForIdle()
        onNodeWithTag("ciacola-review-note-input").assertDoesNotExist()
    }

    private fun ComposeUiTest.shownId(): String? =
        onNodeWithTag(FIELD).fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text

    private companion object {
        const val FIELD = "ciacola-review-conv-id-input"
    }
}
