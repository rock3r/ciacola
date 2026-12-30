package dev.sebastiano.ciacola.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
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
import org.junit.Rule

/** A Conversation ID that is typed but not saved is still there when the Review panel opens again. */
@OptIn(ExperimentalTestApi::class)
class ReviewConversationIdDraftTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private val root: Path = Files.createTempDirectory("ciacola-review-conversation-draft-")
    private val coordinator = ReviewStageCoordinator()
    private var isOpen by mutableStateOf(true)

    @AfterTest
    fun tearDown() {
        reviewStores.closeAll()
        root.toFile().deleteRecursively()
    }

    @Test
    fun aTypedIdComesBackWithThePanelAndIsStillNotSaved() = runComposeUiTest {
        val store = showPanel()
        openAgentSettings()
        type("typed")

        closePanel()
        openPanel()

        // The settings are open too: Send uses the ID in the field, so the author has to see it.
        assertEquals("typed", shownId())
        assertEquals("", store.config.conversationId)
    }

    @Test
    fun anIdSavedWhileThePanelIsClosedWins() = runComposeUiTest {
        val store = showPanel()
        openAgentSettings()
        type("typed")

        closePanel()
        runOnIdle { store.saveConfig(store.config.copy(conversationId = "newer")) }
        openPanel()

        onNodeWithTag(FIELD).assertDoesNotExist()
        openAgentSettings()
        assertEquals("newer", shownId())
    }

    @Test
    fun anIdPutBackWithEscDoesNotReturn() = runComposeUiTest {
        val store = showPanel()
        runOnIdle { store.saveConfig(store.config.copy(conversationId = "saved")) }
        openAgentSettings()
        onNodeWithTag(FIELD).performClick()
        type("dropped")
        onNodeWithTag(FIELD).performKeyInput { pressKey(Key.Escape) }
        waitForIdle()

        closePanel()
        openPanel()

        onNodeWithTag(FIELD).assertDoesNotExist()
        openAgentSettings()
        assertEquals("saved", shownId())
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
        val storyboard = Storyboard.build(title = "Deck") { scene(frames = listOf(0)) { Box(Modifier) } }
        setContent {
            val window = rememberSlideReviewWindow(
                animatic = rememberAnimatic(storyboard = { storyboard }),
                store = store,
                stageCoordinator = coordinator,
            )
            StudioPopupShortcutRoot(Modifier.size(460.dp, 800.dp)) {
                // The deck's window host composes the panel only while it is open.
                if (isOpen) Box(Modifier.size(460.dp, 800.dp)) { window.Content() }
            }
        }
        waitForIdle()
        return store
    }

    private fun ComposeUiTest.closePanel() {
        runOnIdle { isOpen = false }
        waitForIdle()
        onNodeWithTag(SETTINGS_TOGGLE).assertDoesNotExist()
    }

    private fun ComposeUiTest.openPanel() {
        runOnIdle { isOpen = true }
        waitForIdle()
    }

    private fun ComposeUiTest.openAgentSettings() {
        onNodeWithTag(SETTINGS_TOGGLE).performClick()
        waitForIdle()
    }

    private fun ComposeUiTest.type(id: String) {
        onNodeWithTag(FIELD).performTextReplacement(id)
        waitForIdle()
    }

    private fun ComposeUiTest.shownId(): String? =
        onNodeWithTag(FIELD).fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text

    private companion object {
        const val FIELD = "ciacola-review-panel-conv-id-input"
        const val SETTINGS_TOGGLE = "ciacola-review-agent-config-toggle"
    }
}
