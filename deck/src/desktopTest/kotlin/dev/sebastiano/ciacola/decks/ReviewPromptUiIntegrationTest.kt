package dev.sebastiano.ciacola.decks

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.overview.EaselOverview
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.buildFoundationTestStoryboard
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.ReviewStoreLeakRule
import dev.sebastiano.ciacola.review.SlideReviewWindow
import dev.sebastiano.ciacola.review.rememberReviewStageCoordinator
import dev.sebastiano.ciacola.review.rememberSlideReviewWindow
import dev.sebastiano.ciacola.review.waitUntilShown
import dev.sebastiano.ciacola.ui.decorateInTheme
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule

@OptIn(ExperimentalTestApi::class)
class ReviewPromptUiIntegrationTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    @Test
    fun copyPromptButtonsInComposerFeedAndCardCopyDeckAwareAgentPromptWithCopiedFeedback() = runComposeUiTest {
        val tempRoot = Files.createTempDirectory("ciacola-review-copy-ui-")
        val storyboardDir = Files.createDirectories(tempRoot.resolve(".storyboard"))
        val deckFile = tempRoot.resolve("custom-talk.deck.json").also {
            Files.writeString(it, "{}")
        }
        val copiedPrompts = mutableListOf<String>()
        val store = reviewStores.track(ReviewCommentStore(
            storyboardDir = storyboardDir,
            workspaceRoot = tempRoot,
            defaultDeckId = "custom-talk",
            defaultDeckFilePath = "$deckFile",
            clipboardWriter = { copiedPrompts += it },
            envProvider = { null },
            systemPropertyProvider = { null },
        ))
        try {

            lateinit var reviewWindow: SlideReviewWindow
            setContent {
                val coordinator = rememberReviewStageCoordinator().apply {
                    inspectModeEnabled = true
                }
                val deck = buildFoundationTestStoryboard(stageDecorator = coordinator.stageDecorator)
                val animatic = rememberAnimatic(storyboard = { deck })
                reviewWindow = rememberSlideReviewWindow(
                    animatic = animatic,
                    store = store,
                    stageCoordinator = coordinator,
                    deckIdProvider = { "custom-talk" },
                    deckFilePathProvider = { "${tempRoot.resolve("custom-talk.deck.json")}" },
                    slideIdProvider = { idx -> "s0${idx + 1}" },
                ).apply {
                    visible = true
                }

                Row {
                    Box(Modifier.size(520.dp, 540.dp)) {
                        reviewWindow.decorator.decorateInTheme(isDark = true) {
                            EaselOverview(animatic) {
                                Easel(animatic)
                            }
                        }
                    }
                    Box(Modifier.size(480.dp, 540.dp)) {
                        reviewWindow.Content()
                    }
                }
            }

            waitForIdle()
            onNodeWithTag("ciacola-review-stage", useUnmergedTree = true).performMouseInput {
                click(position = Offset(300f, 240f))
            }
            waitForIdle()
            mainClock.advanceTimeBy(250)
            waitForIdle()

            onNodeWithTag("ciacola-review-note-input").performTextInput("Align headline with left grid")
            waitForIdle()

            // 1. Copy Prompt from composer popup before submitting.
            // The store formats prompts and writes comments on its IO dispatcher, which the test clock
            // does not drive: wait for each result instead of assuming it lands within a frame (#288).
            onNodeWithTag("ciacola-review-composer-copy-prompt").performClick()
            waitForIdle()
            // The copy icon turns into a check and says "Copied" on the click itself, for two
            // seconds of the test clock, so check it before waiting on the store, which lets that
            // clock run on.
            onNodeWithTag("ciacola-review-composer-copy-prompt")
                .assert(hasContentDescription("Copied", substring = true))
            waitUntil(timeoutMillis = 10_000) { copiedPrompts.size == 1 }
            assertTrue(copiedPrompts.last().contains("Deck ID: `custom-talk`"))
            assertTrue(copiedPrompts.last().contains("slideId=s01"))
            val expectedDeckFile = tempRoot.resolve("custom-talk.deck.json").toString()
            assertTrue(copiedPrompts.last().contains("Edit `$expectedDeckFile`"))
            assertTrue(copiedPrompts.last().contains("scripts/ciacola-cli lint --deck=$expectedDeckFile"))

            // 2. Queue the comment so it appears in the Review Feed header + card.
            onNodeWithTag("ciacola-review-queue-button").performClick()
            waitUntil(timeoutMillis = 10_000) { store.comments.size == 1 }
            val savedId = store.comments.toList().single().id
            assertTrue("Comment ID: `$savedId`" in copiedPrompts.single(), "the copied prompt names the saved comment")
            assertTrue("was not in the review queue" in copiedPrompts.single())
            waitUntilShown("ciacola-review-copy-prompt-$savedId")

            // 3. Copy Prompt from Review Feed header.
            onNodeWithTag("ciacola-review-copy-all-prompt").performClick()
            waitUntil(timeoutMillis = 10_000) { copiedPrompts.size == 2 }
            assertTrue(copiedPrompts.last().contains(savedId))
            assertTrue(copiedPrompts.last().contains("Align headline with left grid"))
            assertFalse("was not in the review queue" in copiedPrompts.last(), "the comment is in the queue now")

            // 4. Copy Prompt from individual comment card.
            onNodeWithTag("ciacola-review-copy-prompt-$savedId")
                .performScrollTo()
                .performClick()
            waitUntil(timeoutMillis = 10_000) { copiedPrompts.size == 3 }
            assertTrue(copiedPrompts.last().contains("Studio loads the change by itself"))
        } finally {
            // Close the store before its folder goes: its IO work must not outlive the test (#288).
            runBlocking { store.closeAndAwait() }
            tempRoot.toFile().deleteRecursively()
        }
    }
}
