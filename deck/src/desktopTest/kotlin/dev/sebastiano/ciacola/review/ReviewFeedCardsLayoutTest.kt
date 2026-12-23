package dev.sebastiano.ciacola.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.writeText
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule

@OptIn(ExperimentalTestApi::class)
class ReviewFeedCardsLayoutTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private fun createFakeAgentApi(dir: java.nio.file.Path, exitCode: Int = 0): java.nio.file.Path =
        dir.resolve("fake-agentapi-$exitCode.sh").apply {
            writeText("#!/bin/sh\nexit $exitCode\n")
            Files.setPosixFilePermissions(this, PosixFilePermissions.fromString("rwxr-xr-x"))
        }

    @Test
    fun cardShowsAtMostOneButtonOnOneRowAt460DpWidth() = runComposeUiTest {
        val tempDirQueued = Files.createTempDirectory("ciacola-review-card-queued-460-")
        val tempDirFailed = Files.createTempDirectory("ciacola-review-card-failed-460-")
        try {
            val fakeAgentSuccess = createFakeAgentApi(tempDirQueued, exitCode = 0)
            val fakeAgentFail = createFakeAgentApi(tempDirFailed, exitCode = 1)
            val queuedStore = reviewStores.track(ReviewCommentStore(
                storyboardDir = Files.createDirectories(tempDirQueued.resolve(".storyboard")),
                workspaceRoot = tempDirQueued,
                defaultDeckId = "test-deck",
                envProvider = { key ->
                    when (key) {
                        "CIACOLA_AGENTAPI_BIN" -> fakeAgentSuccess.toAbsolutePath().toString()
                        "CIACOLA_CONVERSATION_ID" -> "conv-460"
                        else -> null
                    }
                },
                systemPropertyProvider = { null },
            )).apply { saveConfig(config.copy(conversationId = "conv-460")) }
            val failedStore = reviewStores.track(ReviewCommentStore(
                storyboardDir = Files.createDirectories(tempDirFailed.resolve(".storyboard")),
                workspaceRoot = tempDirFailed,
                defaultDeckId = "test-deck",
                envProvider = { key ->
                    when (key) {
                        "CIACOLA_AGENTAPI_BIN" -> fakeAgentFail.toAbsolutePath().toString()
                        "CIACOLA_CONVERSATION_ID" -> "conv-460"
                        else -> null
                    }
                },
                systemPropertyProvider = { null },
            )).apply { saveConfig(config.copy(conversationId = "conv-460")) }

            val queued = SlideReviewComment(
                id = "rc-460-queued",
                sceneIndex = 0,
                frameIndex = 0,
                sceneCount = 1,
                frameCount = 1,
                sceneTitle = "Slide One",
                stageX = 120f,
                stageY = 140f,
                target = ReviewTargetHit(kind = "Text", label = "Headline", textSnippet = "Headline copy", bounds = null),
                note = "Check Send Now wrapping at 460dp review feed width",
                status = ReviewCommentStatus.Queued,
                createdAt = "2026-11-26T10:00:00Z",
            )
            val failed = SlideReviewComment(
                id = "rc-460-failed",
                sceneIndex = 0,
                frameIndex = 0,
                sceneCount = 1,
                frameCount = 1,
                sceneTitle = "Slide One",
                stageX = 320f,
                stageY = 240f,
                target = ReviewTargetHit(kind = "Shape", label = "Card", textSnippet = "", bounds = null),
                note = "Retry send button must also fit on the same row as Resolve",
                status = ReviewCommentStatus.Queued,
                createdAt = "2026-11-26T10:00:01Z",
            )
            runBlocking {
                queuedStore.submitComment(queued, dispatchImmediate = false)
                failedStore.submitComment(failed, dispatchImmediate = true)
            }
            assertEquals(ReviewCommentStatus.Queued, queuedStore.comments.toList().first { it.id == queued.id }.status)
            assertEquals(
                ReviewCommentStatus.Failed,
                failedStore.comments.toList().first { it.id == failed.id }.status,
                "Failed dispatch must persist ReviewCommentStatus.Failed so Retry Send renders",
            )

            setContent {
                val c1 = rememberReviewStageCoordinator()
                val c2 = rememberReviewStageCoordinator()
                val storyboard = Storyboard.build(title = "ReviewLayout") {
                    scene(frames = listOf(0)) { Box(Modifier) }
                }
                val animatic = rememberAnimatic(storyboard = { storyboard })
                val w1 = rememberSlideReviewWindow(animatic = animatic, store = queuedStore, stageCoordinator = c1).also {
                    it.visible = true
                }
                val w2 = rememberSlideReviewWindow(animatic = animatic, store = failedStore, stageCoordinator = c2).also {
                    it.visible = true
                }
                CiacolaJewelTheme(isDark = true) {
                    androidx.compose.foundation.layout.Column(Modifier.size(460.dp, 900.dp)) {
                        Box(Modifier.weight(1f)) { w1.Content() }
                        Box(Modifier.weight(1f)) { w2.Content() }
                    }
                }
            }
            waitForIdle()

            // One button at most per card, as on the pin (#198): Retry after a failed send, none
            // for a waiting comment, whose Send now lives in More and in the panel's toolbar.
            for ((item, expectedPrimary) in listOf(queued to null, failed to "Retry")) {
                val actionsRowBounds = onNodeWithTag("ciacola-review-card-actions-${item.id}", useUnmergedTree = true)
                    .getBoundsInRoot()
                val copyBounds = onNodeWithTag("ciacola-review-copy-prompt-${item.id}", useUnmergedTree = true)
                    .assertIsDisplayed()
                    .getBoundsInRoot()
                val moreBounds = onNodeWithTag("ciacola-review-pin-more-${item.id}", useUnmergedTree = true)
                    .assertIsDisplayed()
                    .getBoundsInRoot()
                val primaryNodes = onAllNodesWithTag("ciacola-review-retry-${item.id}", useUnmergedTree = true)
                    .fetchSemanticsNodes()
                val rowItems = mutableListOf(copyBounds, moreBounds)
                if (expectedPrimary == null) {
                    assertEquals(0, primaryNodes.size, "A waiting comment's card has no button of its own")
                } else {
                    rowItems += onNodeWithTag("ciacola-review-retry-${item.id}")
                        .assertIsDisplayed()
                        .assertTextContains(expectedPrimary, substring = true)
                        .getBoundsInRoot()
                }
                assertEquals(
                    0,
                    onAllNodesWithTag("ciacola-review-mark-applied-${item.id}", useUnmergedTree = true).fetchSemanticsNodes().size,
                    "Mark as applied lives in More, not as a button",
                )

                for (b in rowItems) {
                    assertTrue(
                        abs((b.top.value + b.bottom.value) - (copyBounds.top.value + copyBounds.bottom.value)) / 2f <= 1f,
                        "Expected single action row at 460dp for ${item.id}; got $b vs $copyBounds",
                    )
                    assertTrue(
                        b.left.value >= actionsRowBounds.left.value - 0.5f &&
                            b.right.value <= actionsRowBounds.right.value + 0.5f,
                        "Action button $b clipped outside $actionsRowBounds",
                    )
                }
            }

            // More holds the rest in sentence case, and Discard… still asks first.
            onNodeWithTag("ciacola-review-pin-more-${queued.id}", useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag("ciacola-review-pin-action-SendNow-${queued.id}", useUnmergedTree = true)
                .assertTextContains("Send now")
            onNodeWithTag("ciacola-review-pin-action-MarkApplied-${queued.id}", useUnmergedTree = true)
                .assertTextContains("Mark as applied")
            onNodeWithTag("ciacola-review-pin-action-Discard-${queued.id}", useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag("ciacola-review-card-discard-confirm-${queued.id}", useUnmergedTree = true).assertIsDisplayed()
        } finally {
            reviewStores.closeAll()
            tempDirQueued.toFile().deleteRecursively()
            tempDirFailed.toFile().deleteRecursively()
        }
    }

    @Test
    fun deliveredCommentOffersNoRetrySend() = runComposeUiTest {
        val tempDir = Files.createTempDirectory("ciacola-review-card-delivered-")
        try {
            val fakeAgentSuccess = createFakeAgentApi(tempDir, exitCode = 0)
            val store = reviewStores.track(ReviewCommentStore(
                storyboardDir = Files.createDirectories(tempDir.resolve(".storyboard")),
                workspaceRoot = tempDir,
                defaultDeckId = "test-deck",
                envProvider = { key ->
                    when (key) {
                        "CIACOLA_AGENTAPI_BIN" -> fakeAgentSuccess.toAbsolutePath().toString()
                        "CIACOLA_CONVERSATION_ID" -> "conv-delivered"
                        else -> null
                    }
                },
                systemPropertyProvider = { null },
            )).apply { saveConfig(config.copy(conversationId = "conv-delivered")) }
            val delivered = SlideReviewComment(
                id = "rc-delivered",
                sceneIndex = 0,
                frameIndex = 0,
                sceneCount = 1,
                frameCount = 1,
                sceneTitle = "Slide One",
                stageX = 120f,
                stageY = 140f,
                target = ReviewTargetHit(kind = "Text", label = "Headline", textSnippet = "Headline copy", bounds = null),
                note = "Delivered comments are with the agent and must not offer a retry",
                status = ReviewCommentStatus.Queued,
                createdAt = "2026-12-05T10:00:00Z",
            )
            runBlocking { store.submitComment(delivered, dispatchImmediate = true) }
            assertEquals(
                ReviewCommentStatus.Applying,
                store.comments.toList().first { it.id == delivered.id }.status,
                "A successful dispatch must leave the comment with the agent",
            )

            setContent {
                val coordinator = rememberReviewStageCoordinator()
                val storyboard = Storyboard.build(title = "ReviewDelivered") {
                    scene(frames = listOf(0)) { Box(Modifier) }
                }
                val animatic = rememberAnimatic(storyboard = { storyboard })
                val window = rememberSlideReviewWindow(
                    animatic = animatic,
                    store = store,
                    stageCoordinator = coordinator,
                ).also { it.visible = true }
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(460.dp, 450.dp)) { window.Content() }
                }
            }
            waitForIdle()

            onNodeWithTag("ciacola-review-card-actions-${delivered.id}", useUnmergedTree = true).assertExists()
            assertEquals(
                0,
                onAllNodesWithTag("ciacola-review-retry-${delivered.id}", useUnmergedTree = true)
                    .fetchSemanticsNodes().size,
                "A comment already with the agent must not offer a Retry button",
            )
            onNodeWithTag("ciacola-review-pin-more-${delivered.id}", useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag("ciacola-review-pin-action-MarkApplied-${delivered.id}", useUnmergedTree = true).assertExists()
            onNodeWithTag("ciacola-review-pin-action-Discard-${delivered.id}", useUnmergedTree = true).assertExists()
        } finally {
            reviewStores.closeAll()
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun unconfiguredAgentKeepsSetAgentInTheMoreMenu() = runComposeUiTest {
        val tempDir = Files.createTempDirectory("ciacola-review-set-agent-460-")
        try {
            val storyboardDir = Files.createDirectories(tempDir.resolve(".storyboard"))
            val fakeAgentApi = createFakeAgentApi(tempDir)
            val store = reviewStores.track(ReviewCommentStore(
                storyboardDir = storyboardDir,
                workspaceRoot = tempDir,
                defaultDeckId = "test-deck",
                envProvider = { key ->
                    if (key == "CIACOLA_AGENTAPI_BIN") fakeAgentApi.toAbsolutePath().toString() else null
                },
                systemPropertyProvider = { null },
            ))
            val queued = SlideReviewComment(
                id = "rc-460-unconfigured",
                sceneIndex = 0,
                frameIndex = 0,
                sceneCount = 1,
                frameCount = 1,
                sceneTitle = "Slide One",
                stageX = 120f,
                stageY = 140f,
                target = ReviewTargetHit(kind = "Text", label = "Headline", textSnippet = "Headline copy", bounds = null),
                note = "Set Agent button and Resolve must stay on one row at 460dp",
                status = ReviewCommentStatus.Queued,
                createdAt = "2026-11-26T10:00:00Z",
            )
            runBlocking { store.submitComment(queued, dispatchImmediate = false) }

            setContent {
                val coordinator = rememberReviewStageCoordinator()
                val storyboard = Storyboard.build(title = "ReviewLayout") {
                    scene(frames = listOf(0)) { Box(Modifier) }
                }
                val animatic = rememberAnimatic(storyboard = { storyboard })
                val window = rememberSlideReviewWindow(
                    animatic = animatic,
                    store = store,
                    stageCoordinator = coordinator,
                )
                window.visible = true
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(460.dp, 640.dp)) {
                        window.Content()
                    }
                }
            }
            waitForIdle()

            // No agent connection: Set agent… is in More, and the card shows no button.
            onNodeWithTag("ciacola-review-card-actions-${queued.id}", useUnmergedTree = true).assertExists()
            onNodeWithTag("ciacola-review-copy-prompt-${queued.id}", useUnmergedTree = true).assertIsDisplayed()
            assertEquals(
                0,
                onAllNodesWithTag("ciacola-review-set-agent-${queued.id}", useUnmergedTree = true).fetchSemanticsNodes().size,
            )
            onNodeWithTag("ciacola-review-pin-more-${queued.id}", useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag("ciacola-review-pin-action-SetAgent-${queued.id}", useUnmergedTree = true)
                .assertTextContains("Set agent…")
        } finally {
            reviewStores.closeAll()
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun sendNowDoesNotSaveADetectedConversation() =
        assertADetectedConversationIsNotSaved(agentExitCode = 0, dispatchFirst = false) { "ciacola-review-send-queued" }

    @Test
    fun retryDoesNotSaveADetectedConversation() =
        assertADetectedConversationIsNotSaved(agentExitCode = 1, dispatchFirst = true) { id -> "ciacola-review-retry-$id" }

    /**
     * A saved conversation wins over the one of the running session, so a saved detected one would get
     * the comments of every later session.
     */
    private fun assertADetectedConversationIsNotSaved(
        agentExitCode: Int,
        dispatchFirst: Boolean,
        buttonTag: (commentId: String) -> String,
    ) = runComposeUiTest {
        val tempDir = Files.createTempDirectory("ciacola-review-detected-")
        try {
            val fakeAgentApi = createFakeAgentApi(tempDir, exitCode = agentExitCode)
            val store = reviewStores.track(ReviewCommentStore(
                storyboardDir = Files.createDirectories(tempDir.resolve(".storyboard")),
                workspaceRoot = tempDir,
                defaultDeckId = "test-deck",
                envProvider = { key ->
                    when (key) {
                        "CIACOLA_AGENTAPI_BIN" -> fakeAgentApi.toAbsolutePath().toString()
                        "CIACOLA_CONVERSATION_ID" -> "conv-detected"
                        else -> null
                    }
                },
                systemPropertyProvider = { null },
            ))
            val comment = SlideReviewComment(
                id = "rc-detected",
                sceneIndex = 0,
                frameIndex = 0,
                sceneCount = 1,
                frameCount = 1,
                sceneTitle = "Slide One",
                stageX = 120f,
                stageY = 140f,
                target = ReviewTargetHit(kind = "Text", label = "Headline", textSnippet = "Headline copy", bounds = null),
                note = "Sent to the conversation of this session",
                status = ReviewCommentStatus.Queued,
                createdAt = "2026-12-05T10:00:00Z",
            )
            runBlocking { store.submitComment(comment, dispatchImmediate = dispatchFirst) }
            assertEquals("conv-detected", store.effectiveConversationId())
            assertEquals("", store.config.conversationId, "nothing is saved before the click")

            setContent {
                val coordinator = rememberReviewStageCoordinator()
                val storyboard = Storyboard.build(title = "ReviewDetected") {
                    scene(frames = listOf(0)) { Box(Modifier) }
                }
                val animatic = rememberAnimatic(storyboard = { storyboard })
                val window = rememberSlideReviewWindow(
                    animatic = animatic,
                    store = store,
                    stageCoordinator = coordinator,
                ).also { it.visible = true }
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(460.dp, 640.dp)) { window.Content() }
                }
            }
            waitForIdle()
            waitUntilShown(buttonTag(comment.id))
            onNodeWithTag(buttonTag(comment.id)).performClick()
            waitForIdle()

            assertEquals("", store.config.conversationId, "the detected conversation is used, not saved")
        } finally {
            reviewStores.closeAll()
            tempDir.toFile().deleteRecursively()
        }
    }
}
