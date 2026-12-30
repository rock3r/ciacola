package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.review.ReviewCommentStatus
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.ReviewStoreLeakRule
import dev.sebastiano.ciacola.review.ReviewTargetHit
import dev.sebastiano.ciacola.review.SlideReviewComment
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import org.junit.Rule

/** "Mark as Applied" on a comment that an agent answered before. */
class ReviewMarkAppliedAfterFailureTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private val dir: Path = Files.createTempDirectory("ciacola-review-mark-applied-")

    @AfterTest
    fun tearDown() {
        reviewStores.closeAll()
        dir.toFile().deleteRecursively()
    }

    @Test
    fun theReasonAnAgentGaveForFailingGoesAway() {
        val marked = markAppliedAfter(ReviewCommentStatus.Failed, "could not find the title")

        assertEquals(ReviewCommentStatus.Applied, marked.status)
        assertEquals("Marked applied manually", marked.resolution)
        assertNull(marked.deliveryError)
    }

    @Test
    fun whatAnAgentWroteAboutTheAppliedChangeStays() {
        val marked = markAppliedAfter(ReviewCommentStatus.Applied, "made the title bigger")

        assertEquals(ReviewCommentStatus.Applied, marked.status)
        assertEquals("made the title bigger", marked.resolution)
    }

    /** An agent answers the comment with [status] and [resolution], then the author marks it as applied. */
    private fun markAppliedAfter(status: ReviewCommentStatus, resolution: String): SlideReviewComment {
        val commentsFile = dir.resolve(DeckReviewCli.COMMENTS_FILE_NAME)
        val store = reviewStores.track(
            ReviewCommentStore(
                storyboardDir = dir,
                workspaceRoot = dir,
                envProvider = { null },
                systemPropertyProvider = { null },
                useWatchService = false,
                configFile = dir.resolve("config").resolve(ReviewCommentStore.CONFIG_FILE_NAME),
            ),
        )
        runBlocking { store.submitComment(comment, dispatchImmediate = false) }
        DeckReviewCli.runResolve(
            commentsFile = commentsFile,
            commentId = comment.id,
            resolution = resolution,
            status = status,
            out = {},
        )
        runBlocking {
            store.reloadFromDiskAsync()
            store.markCommentAppliedAsync(comment.id)
        }
        return DeckReviewCli.readComments(commentsFile).single()
    }

    private val comment = SlideReviewComment(
        id = "rc-1",
        sceneIndex = 0,
        frameIndex = 0,
        sceneCount = 1,
        frameCount = 1,
        stageX = 0f,
        stageY = 0f,
        target = ReviewTargetHit(kind = "text", label = "Title"),
        note = "note",
        createdAt = "2026-12-28T00:00:00Z",
    )
}
