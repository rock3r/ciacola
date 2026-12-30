package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.review.ReviewAgentHeartbeat
import dev.sebastiano.ciacola.review.ReviewAgentStatus
import dev.sebastiano.ciacola.review.ReviewCommentStatus
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.ReviewTargetHit
import dev.sebastiano.ciacola.review.SlideReviewComment
import dev.sebastiano.ciacola.review.readAgentStatus
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json

/** The agent keeps a heartbeat while it waits, so Studio can say whether anybody is listening. */
class DeckReviewHeartbeatTest {

    private val json = Json { encodeDefaults = true }

    private fun comment(id: String) = SlideReviewComment(
        id = id,
        sceneIndex = 0,
        frameIndex = 0,
        sceneCount = 1,
        frameCount = 1,
        sceneTitle = "Title",
        stageX = 0f,
        stageY = 0f,
        target = ReviewTargetHit(kind = "Text", label = "Title", textSnippet = "Title"),
        note = "make it bigger",
        status = ReviewCommentStatus.Queued,
        createdAt = "2026-12-04T10:00:00Z",
    )

    private fun dirWith(vararg comments: SlideReviewComment): Path {
        val dir = Files.createTempDirectory("review-heartbeat")
        Files.writeString(dir.resolve(DeckReviewCli.COMMENTS_FILE_NAME), json.encodeToString(comments.toList()))
        return dir
    }

    @Test
    fun aWaitBeatsWhileItPollsAndSaysItStoppedListeningWhenItTimesOut() {
        val dir = dirWith()
        val heartbeat = dir.resolve(DeckReviewCli.HEARTBEAT_FILE_NAME)
        var now = 1_000_000L
        val listeningBeats = mutableListOf<Long>()

        val exit = DeckReviewCli.runWait(
            commentsFile = dir.resolve(DeckReviewCli.COMMENTS_FILE_NAME),
            takenFile = dir.resolve(DeckReviewCli.TAKEN_FILE_NAME),
            timeoutMillis = 60_000L,
            pollMillis = 1_000L,
            out = {},
            outputFailed = { false },
            nowMillis = { now },
            sleep = { slept ->
                // What a deck polling the file would see between two polls.
                val beat = assertNotNull(ReviewAgentHeartbeat.read(heartbeat), "a beat exists while waiting")
                assertTrue(beat.listening, "listening while the wait polls")
                listeningBeats += beat.seenAtInstant()!!.toEpochMilli()
                now += slept
            },
            heartbeatFile = heartbeat,
            heartbeatIntervalMillis = 15_000L,
        )

        assertEquals(DeckReviewCli.EXIT_TIMEOUT, exit)
        // Rewritten every 15 s of the minute, not on every one-second poll.
        assertEquals(listOf(1_000_000L, 1_015_000L, 1_030_000L, 1_045_000L), listeningBeats.distinct())
        val last = assertNotNull(ReviewAgentHeartbeat.read(heartbeat))
        assertFalse(last.listening, "a wait that returned is no longer listening")
        assertEquals(Instant.ofEpochMilli(now), last.seenAtInstant())
    }

    @Test
    fun aWaitThatHandsOverARequestAlsoStopsListening() {
        val dir = dirWith(comment("rc-1"))
        val heartbeat = dir.resolve(DeckReviewCli.HEARTBEAT_FILE_NAME)
        // A moving clock: if the request were not handed over, the wait times out instead of hanging.
        var now = 5_000L

        val exit = DeckReviewCli.runWait(
            commentsFile = dir.resolve(DeckReviewCli.COMMENTS_FILE_NAME),
            takenFile = dir.resolve(DeckReviewCli.TAKEN_FILE_NAME),
            timeoutMillis = 1_000L,
            out = {},
            outputFailed = { false },
            nowMillis = { now },
            sleep = { now += it },
            heartbeatFile = heartbeat,
        )

        assertEquals(DeckReviewCli.EXIT_OK, exit)
        assertFalse(assertNotNull(ReviewAgentHeartbeat.read(heartbeat)).listening)
    }

    @Test
    fun resolvingARequestCountsAsASignOfLife() {
        val dir = dirWith(comment("rc-1"))
        val heartbeat = dir.resolve(DeckReviewCli.HEARTBEAT_FILE_NAME)
        val at = Instant.parse("2026-12-04T10:05:00Z")

        val exit = DeckReviewCli.runResolve(
            commentsFile = dir.resolve(DeckReviewCli.COMMENTS_FILE_NAME),
            commentId = "rc-1",
            resolution = "made it bigger",
            status = ReviewCommentStatus.Applied,
            takenFile = dir.resolve(DeckReviewCli.TAKEN_FILE_NAME),
            out = {},
            heartbeatFile = heartbeat,
            now = { at },
        )

        assertEquals(DeckReviewCli.EXIT_OK, exit)
        assertEquals(ReviewAgentHeartbeat.Beat(at.toString(), listening = false), ReviewAgentHeartbeat.read(heartbeat))
    }

    @Test
    fun exportingRequestsCountsAsASignOfLife() {
        val dir = dirWith(comment("rc-1"))
        val heartbeat = dir.resolve(DeckReviewCli.HEARTBEAT_FILE_NAME)
        val at = Instant.parse("2026-12-04T10:05:00Z")

        val exit = DeckReviewCli.runExport(
            commentsFile = dir.resolve(DeckReviewCli.COMMENTS_FILE_NAME),
            takenFile = dir.resolve(DeckReviewCli.TAKEN_FILE_NAME),
            includeTaken = false,
            jsonOutput = false,
            out = {},
            heartbeatFile = heartbeat,
            now = { at },
        )

        assertEquals(DeckReviewCli.EXIT_OK, exit)
        assertEquals(ReviewAgentHeartbeat.Beat(at.toString(), listening = false), ReviewAgentHeartbeat.read(heartbeat))
    }

    /** `review-wait` at [start], with a clock that only moves while it sleeps. */
    private fun wait(dir: Path, start: Instant): Int {
        var now = start.toEpochMilli()
        return DeckReviewCli.runWait(
            commentsFile = dir.resolve(DeckReviewCli.COMMENTS_FILE_NAME),
            takenFile = dir.resolve(DeckReviewCli.TAKEN_FILE_NAME),
            timeoutMillis = 1_000L,
            out = {},
            outputFailed = { false },
            nowMillis = { now },
            sleep = { now += it },
            heartbeatFile = dir.resolve(DeckReviewCli.HEARTBEAT_FILE_NAME),
        )
    }

    private fun resolve(dir: Path, id: String, at: Instant): Int = DeckReviewCli.runResolve(
        commentsFile = dir.resolve(DeckReviewCli.COMMENTS_FILE_NAME),
        commentId = id,
        resolution = "done",
        takenFile = dir.resolve(DeckReviewCli.TAKEN_FILE_NAME),
        out = {},
        heartbeatFile = dir.resolve(DeckReviewCli.HEARTBEAT_FILE_NAME),
        now = { at },
    )

    /** What Studio says about the agent at [now]. */
    private fun statusInStudio(dir: Path, now: Instant): ReviewAgentStatus {
        val store = ReviewCommentStore(storyboardDir = dir, workspaceRoot = dir, useWatchService = false)
        return try {
            runBlocking { store.awaitReady() }
            store.readAgentStatus(now)
        } finally {
            store.close()
        }
    }

    @Test
    fun anAgentThatClosesItsRequestsOneByOneStillWorksOnTheRestAfterHalfAnHour() {
        val dir = dirWith(comment("rc-1"), comment("rc-2"), comment("rc-3"))
        // The claims carry the real time, so the story starts now.
        val start = Instant.now()
        assertEquals(DeckReviewCli.EXIT_OK, wait(dir, start))
        assertEquals(DeckReviewCli.EXIT_OK, resolve(dir, "rc-1", start.plus(Duration.ofMinutes(20))))
        assertEquals(DeckReviewCli.EXIT_OK, resolve(dir, "rc-2", start.plus(Duration.ofMinutes(40))))

        val status = statusInStudio(dir, start.plus(Duration.ofMinutes(41)))
        assertEquals(1, (status as? ReviewAgentStatus.Working)?.requestCount, "status was $status")

        // It never closes the last one: it does not work for ever.
        val later = statusInStudio(dir, start.plus(Duration.ofMinutes(80)))
        assertEquals(1, (later as? ReviewAgentStatus.Away)?.heldCount, "status was $later")
    }

    @Test
    fun aWaitThatTimesOutIsNoWorkOnAnOldRequest() {
        val dir = dirWith(comment("rc-1"))
        val start = Instant.now()
        assertEquals(DeckReviewCli.EXIT_OK, wait(dir, start))
        val again = start.plus(Duration.ofHours(2))
        assertEquals(DeckReviewCli.EXIT_TIMEOUT, wait(dir, again))

        val status = statusInStudio(dir, again.plus(Duration.ofMinutes(1)))
        assertEquals(1, (status as? ReviewAgentStatus.Away)?.heldCount, "status was $status")
    }

    @Test
    fun aWaitWithoutAHeartbeatFileWritesNone() {
        val dir = dirWith()
        var now = 0L
        DeckReviewCli.runWait(
            commentsFile = dir.resolve(DeckReviewCli.COMMENTS_FILE_NAME),
            takenFile = dir.resolve(DeckReviewCli.TAKEN_FILE_NAME),
            timeoutMillis = 10L,
            out = {},
            outputFailed = { false },
            nowMillis = { now },
            sleep = { now += it },
        )
        assertFalse(Files.exists(dir.resolve(DeckReviewCli.HEARTBEAT_FILE_NAME)))
    }
}
