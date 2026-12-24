package dev.sebastiano.ciacola.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.overview.EaselOverview
import dev.bnorm.storyboard.easel.rememberAnimatic
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.requestFocus
import dev.sebastiano.ciacola.buildFoundationTestStoryboard
import dev.sebastiano.ciacola.ui.decorateInTheme
import java.nio.file.Files
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule

@OptIn(ExperimentalTestApi::class)
class ReviewUnconfiguredConversationTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    @Test
    fun blankConversationIdValidatesInlineOnSendAndHudOpensReviewConfigurationPanel() = runComposeUiTest {
        val tempRoot = Files.createTempDirectory("ciacola-review-unconfigured")
        val storyboardDir = Files.createDirectories(tempRoot.resolve(".storyboard"))
        // A push command exists here: this test is about a blank Conversation ID, not about having
        // nothing to push to (which hides Send altogether).
        val fakeAgentApi = tempRoot.resolve("fake-agentapi.sh").apply {
            writeText("#!/bin/sh\nexit 0\n")
            // setPosixFilePermissions throws on Windows; toFile().setExecutable is portable.
            toFile().setExecutable(true)
        }
        val store = reviewStores.track(ReviewCommentStore(
            storyboardDir = storyboardDir,
            workspaceRoot = tempRoot,
            envProvider = { key -> if (key == "CIACOLA_AGENTAPI_BIN") fakeAgentApi.toAbsolutePath().toString() else null },
            systemPropertyProvider = { null },
        ))
        assertEquals("", store.effectiveConversationId(), "Precondition: fresh store must have blank Conversation ID")

        lateinit var coordinator: ReviewStageCoordinator
        lateinit var reviewWindow: SlideReviewWindow

        setContent {
            coordinator = rememberReviewStageCoordinator()
            val deck = buildFoundationTestStoryboard(
                stageDecorator = coordinator.stageDecorator,
            )
            val animatic = rememberAnimatic(storyboard = { deck })
            reviewWindow = rememberSlideReviewWindow(
                animatic = animatic,
                store = store,
                stageCoordinator = coordinator,
            )
            Column {
                Box(Modifier.size(960.dp, 540.dp)) {
                    reviewWindow.decorator.decorateInTheme(isDark = true) {
                        EaselOverview(animatic) {
                            Easel(animatic)
                        }
                    }
                }
                if (reviewWindow.visible) {
                    Box(Modifier.size(460.dp, 540.dp)) {
                        reviewWindow.Content()
                    }
                }
            }
        }

        waitForIdle()
        runOnIdle { coordinator.inspectModeEnabled = true }
        waitForIdle()

        onNodeWithTag("ciacola-review-stage", useUnmergedTree = true).performMouseInput {
            click(position = Offset(300f, 240f))
        }
        waitForIdle()
        mainClock.advanceTimeBy(250)
        waitForIdle()

        assertNotNull(coordinator.pendingSelection, "Composer should open on Inspect click")
        onNodeWithTag("ciacola-review-note-input").performTextInput("Tighten headline spacing")
        waitForIdle()

        // Clicking primary Send without a Conversation ID must NOT silently dismiss and pretend to send.
        onNodeWithTag("ciacola-review-send-button").performClick()
        waitForIdle()
        mainClock.advanceTimeBy(250)
        waitForIdle()

        assertNotNull(
            coordinator.pendingSelection,
            "Composer must remain open with inline validation when Conversation ID is blank",
        )
        assertTrue(store.comments.isEmpty(), "Blank-ID Send must not silently persist a demoted comment")
        onNode(hasText("Enter the agent's conversation ID", substring = true)).assertIsDisplayed()
        onNodeWithTag("ciacola-review-conv-id-input").assertIsFocused()

        // Clicking Queue explicitly saves the comment as Queued and closes the composer.
        onNodeWithTag("ciacola-review-queue-button").performClick()
        waitForIdle()
        mainClock.advanceTimeBy(250)
        // The store writes the queue on its own IO dispatcher, which neither waitForIdle nor the
        // test clock waits for.
        waitUntil(conditionDescription = "Queued comment written", timeoutMillis = 5_000) {
            store.comments.size == 1
        }

        assertNull(coordinator.pendingSelection, "Queue should save for later and close composer")
        assertEquals(1, store.comments.size)
        assertEquals(ReviewCommentStatus.Queued, store.comments.single().status)

        // Saving worked, so nothing floats over the stage: the pin and the waiting count say it.
        waitUntil(conditionDescription = "HUD counts the waiting comment", timeoutMillis = 5_000) {
            onAllNodes(hasText("1 waiting")).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(0, onAllNodesWithTag("ciacola-review-notice").fetchSemanticsNodes().size)

        // Clicking the HUD queued button when unconfigured must open the F4 Review configuration panel
        // instead of silently looping Queued -> Applying -> Queued.
        // The button needs the push command, which the store finds on its IO dispatcher.
        waitUntil(conditionDescription = "HUD push button shown", timeoutMillis = 5_000) {
            onAllNodes(hasText("Set agent…") or hasText("Send now")).fetchSemanticsNodes().isNotEmpty()
        }
        onNode(hasText("Set agent…") or hasText("Send now")).performClick()
        waitForIdle()

        assertTrue(reviewWindow.visible, "HUD queued button must open the F4 Review configuration panel when unconfigured")
        onNode(hasText("No agent connection", substring = true)).assertIsDisplayed()
        assertEquals(ReviewCommentStatus.Queued, store.comments.single().status)
        onNodeWithTag("ciacola-review-panel-conv-id-input").assertIsFocused()

        // The settings stay open: a second press brings the keyboard back to the field.
        onNodeWithTag("ciacola-review-panel-save-conv-button").requestFocus()
        onNodeWithTag("ciacola-review-panel-conv-id-input").assertIsNotFocused()
        onAllNodes(hasText("Set agent…")).onFirst().performClick()
        waitForIdle()
        onNodeWithTag("ciacola-review-panel-conv-id-input").assertIsFocused()
    }
}
