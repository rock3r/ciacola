package dev.sebastiano.ciacola.review

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import java.io.IOException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.slf4j.LoggerFactory

/** Review queue log lines carry ids, slides and statuses, never the comment text or agent output. */
class ReviewQueueLogPrivacyTest {
    private val logger = LoggerFactory.getLogger("dev.sebastiano.ciacola.Review") as Logger
    private val appender = ListAppender<ILoggingEvent>()
    private var previousLevel: Level? = null

    @BeforeTest
    fun attach() {
        appender.start()
        logger.addAppender(appender)
        previousLevel = logger.level
        logger.level = Level.TRACE
    }

    @AfterTest
    fun detach() {
        logger.level = previousLevel
        logger.detachAppender(appender)
        appender.stop()
    }

    private fun comment(status: ReviewCommentStatus, resolution: String = "", deliveryError: String? = null) =
        SlideReviewComment(
            id = "rc-7",
            sceneIndex = 2,
            frameIndex = 0,
            sceneCount = 9,
            frameCount = 3,
            sceneTitle = "secret scene title",
            sceneHeader = "secret scene header",
            stageX = 10f,
            stageY = 20f,
            target = ReviewTargetHit(kind = "Text", label = "secret label", textSnippet = "secret snippet", nodeId = "s3:body"),
            note = "secret comment body",
            status = status,
            resolution = resolution,
            deliveryError = deliveryError,
            createdAt = "2026-12-15T10:00:00Z",
            deckId = "foundation",
            slideId = "s3",
        )

    @Test
    fun `review queue events never log the comment, the resolution or agent output`() {
        ReviewQueueLog.requestSaved(comment(ReviewCommentStatus.Queued), sendNow = true)
        ReviewQueueLog.sending(listOf("rc-7"))
        ReviewQueueLog.sent(listOf("rc-7"), durationMs = 12)
        ReviewQueueLog.sendFailed(
            listOf("rc-7"),
            durationMs = 30,
            cause = IOException("agent exited: secret agent output quoting the note"),
            noAgentInstalled = false,
        )
        ReviewQueueLog.claimsChanged(before = emptyList(), after = listOf("rc-7"))
        ReviewQueueLog.queueChanged(
            before = listOf(comment(ReviewCommentStatus.Applying)),
            after = listOf(
                comment(ReviewCommentStatus.Failed, resolution = "secret resolution", deliveryError = "secret error"),
            ),
        )
        ReviewQueueLog.claimReleased("rc-7")

        val lines = appender.list.map { it.formattedMessage + (it.throwableProxy?.message ?: "") }
        assertTrue(lines.size >= 7, lines.joinToString("\n"))
        assertTrue(lines.all { "rc-7" in it || "Review queue" in it }, lines.joinToString("\n"))
        assertTrue(lines.any { "slide s3 changed from Applying to Failed" in it }, lines.joinToString("\n"))
        for (line in lines) assertFalse("secret" in line, line)
    }
}
