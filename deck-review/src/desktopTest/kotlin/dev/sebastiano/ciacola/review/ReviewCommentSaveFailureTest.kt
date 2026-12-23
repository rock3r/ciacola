package dev.sebastiano.ciacola.review

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule

/**
 * When the review file cannot be written, a review action changes nothing and the author is told.
 * A new comment is reported as not saved, so the composer keeps its text.
 */
@OptIn(ExperimentalPathApi::class)
class ReviewCommentSaveFailureTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private lateinit var root: Path
    private lateinit var storyboardDir: Path

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("review-save-failure")
        storyboardDir = Files.createDirectories(root.resolve("storyboard"))
    }

    @AfterTest
    fun tearDown() {
        storyboardDir.toFile().setWritable(true)
        reviewStores.closeAll()
        root.deleteRecursively()
    }

    private fun openStore(env: Map<String, String> = emptyMap()) = reviewStores.track(
        ReviewCommentStore(
            storyboardDir = storyboardDir,
            workspaceRoot = root,
            envProvider = { env[it] },
            systemPropertyProvider = { null },
            useWatchService = false,
            configFile = root.resolve("config").resolve(ReviewCommentStore.CONFIG_FILE_NAME),
        ),
    )

    /** A store with an agent command that runs [script]. */
    private fun openStoreWithAgent(script: String): ReviewCommentStore {
        val bin = root.resolve("fake-agent.sh")
        Files.writeString(bin, "#!/bin/sh\n$script\n")
        bin.toFile().setExecutable(true)
        return openStore(mapOf("CIACOLA_AGENTAPI_BIN" to bin.toString(), "CIACOLA_CONVERSATION_ID" to "conversation"))
    }

    /** The lock file exists and still opens, but the queue needs a temporary file in this folder. */
    private fun blockWrites() {
        check(storyboardDir.toFile().setWritable(false)) { "could not make the test folder read-only" }
    }

    private fun ReviewCommentStore.onDisk(): List<SlideReviewComment> =
        json.decodeFromString<List<SlideReviewComment>>(Files.readString(commentsFile))

    private fun assertNothingChanged(store: ReviewCommentStore, before: List<SlideReviewComment>, noticeTitle: String) {
        assertEquals(before, store.onDisk(), "the review file must be left as it was")
        assertEquals(before, store.comments.toList(), "the list must show what is on disk")
        assertEquals(ReviewNoticeKind.Failed, store.activityNotice?.kind)
        assertEquals(noticeTitle, store.activityNotice?.title)
    }

    private fun comment(id: String) = SlideReviewComment(
        id = id,
        sceneIndex = 0,
        frameIndex = 0,
        sceneCount = 1,
        frameCount = 1,
        sceneTitle = "Slide",
        sceneHeader = "",
        themePreset = "KeynoteLight",
        stageX = 0f,
        stageY = 0f,
        target = ReviewTargetHit(kind = "text", label = "Title"),
        note = "note $id",
        createdAt = "2026-11-24T00:00:00Z",
    )

    @Test
    fun aCommentThatCannotBeWrittenIsReportedAsNotSaved() = runBlocking {
        val store = openStore()
        assertNotNull(store.submitComment(comment("rc-saved"), dispatchImmediate = false))

        blockWrites()
        val saved = store.submitComment(comment("rc-lost"), dispatchImmediate = false)

        assertNull(saved, "a failed write must not be reported as a saved comment")
        assertEquals(listOf("rc-saved"), store.comments.map { it.id })
        assertEquals(ReviewNoticeKind.Failed, store.activityNotice?.kind)
    }

    @Test
    fun aScreenshotThatCannotBeWrittenIsReportedAsNotSaved() = runBlocking {
        val store = openStore()
        // A file where the captures folder should be: creating the folder fails.
        Files.writeString(store.capturesDir, "")

        val saved = store.submitComment(comment("rc-lost"), dispatchImmediate = false, pngBytes = byteArrayOf(1))

        assertNull(saved)
        assertEquals(emptyList(), store.comments.map { it.id })
        assertEquals(ReviewNoticeKind.Failed, store.activityNotice?.kind)
    }

    @Test
    fun aCommentThatCannotBeDiscardedStaysInTheList() = runBlocking {
        val store = openStore()
        assertNotNull(store.submitComment(comment("rc-1"), dispatchImmediate = false))
        val before = store.onDisk()

        blockWrites()
        store.deleteCommentAsync("rc-1")

        assertNothingChanged(store, before, "Could not discard the comment")
        assertTrue(store.trashedComments.isEmpty(), "a comment that was not discarded must not offer Undo")
    }

    @Test
    fun aCommentThatCannotBeMarkedAppliedKeepsItsStatus() = runBlocking {
        val store = openStore()
        assertNotNull(store.submitComment(comment("rc-1"), dispatchImmediate = false))
        val before = store.onDisk()

        blockWrites()
        store.markCommentAppliedAsync("rc-1")

        assertNothingChanged(store, before, "Could not mark the comment as applied")
    }

    @Test
    fun aFailedWriteLeavesTheCommentWithItsAgent() = runBlocking {
        val store = openStore()
        assertNotNull(store.submitComment(comment("rc-1"), dispatchImmediate = false))
        ReviewClaims.write(store.claimsFile, listOf(ReviewClaim("rc-1")))
        store.reloadClaimsAsync()
        val before = store.onDisk()

        blockWrites()
        store.markCommentAppliedAsync("rc-1")
        assertNothingChanged(store, before, "Could not mark the comment as applied")
        store.deleteCommentAsync("rc-1")
        assertNothingChanged(store, before, "Could not discard the comment")

        assertEquals(setOf("rc-1"), ReviewClaims.readIds(store.claimsFile))
        assertEquals(listOf("rc-1"), store.claimedIds.toList())
    }

    @Test
    fun aCommentThatCannotBeRestoredStaysInTheDiscardedList() = runBlocking {
        val store = openStore()
        assertNotNull(store.submitComment(comment("rc-kept"), dispatchImmediate = false))
        assertNotNull(store.submitComment(comment("rc-gone"), dispatchImmediate = false))
        store.deleteCommentAsync("rc-gone")
        val before = store.onDisk()

        blockWrites()
        assertNull(store.restoreLastDeletedAsync())
        assertNothingChanged(store, before, "Could not restore the comment")
        store.activityNotice?.let { store.dismissNotice(it.id) }
        assertFalse(store.restoreComment("rc-gone"))
        assertNothingChanged(store, before, "Could not restore the comment")
        assertEquals(listOf("rc-gone"), store.trashedComments.map { it.id })

        // Undo works once the file can be written again.
        storyboardDir.toFile().setWritable(true)
        assertEquals("rc-gone", store.restoreLastDeletedAsync()?.id)
        assertEquals(listOf("rc-kept", "rc-gone"), store.onDisk().map { it.id })
        assertTrue(store.trashedComments.isEmpty())
    }

    @Test
    fun retryDoesNotSendACommentThatCannotBeMarkedAsSent() = runBlocking {
        val sent = root.resolve("sent")
        val store = openStoreWithAgent("touch '$sent'")
        assertNotNull(store.submitComment(comment("rc-1"), dispatchImmediate = false))
        val before = store.onDisk()

        blockWrites()
        store.retryComment("rc-1")

        assertNothingChanged(store, before, "Could not send the comment to the agent")
        assertFalse(Files.exists(sent), "the agent must not get a comment that the file still offers")
    }

    @Test
    fun sendNowDoesNotSendCommentsThatCannotBeMarkedAsSent() = runBlocking {
        val sent = root.resolve("sent")
        val store = openStoreWithAgent("touch '$sent'")
        assertNotNull(store.submitComment(comment("rc-1"), dispatchImmediate = false))
        assertNotNull(store.submitComment(comment("rc-2"), dispatchImmediate = false))
        val before = store.onDisk()

        blockWrites()
        assertEquals(0, store.flushQueued())

        assertNothingChanged(store, before, "Could not send the comments to the agent")
        assertFalse(Files.exists(sent), "the agent must not get comments that the file still offers")
    }

    @Test
    fun aFailedSendThatCannotBeSavedTellsTheAuthorToSendAgain() = runBlocking {
        // The comment is saved as sent, then the send fails, and by then the file cannot be written.
        val store = openStoreWithAgent("chmod a-w '$storyboardDir'\nexit 1")

        val returned = store.submitComment(comment("rc-1"), dispatchImmediate = true)

        assertEquals(ReviewCommentStatus.Applying, store.onDisk().single().status)
        assertEquals(store.onDisk(), store.comments.toList(), "the list must show what is on disk")
        assertEquals(store.onDisk().single(), returned, "the comment itself is saved")
        assertEquals(ReviewNoticeKind.Failed, store.activityNotice?.kind)
        assertEquals(sendFailureNotSavedNotice(count = 1).second, store.activityNotice?.detail)
    }
}
