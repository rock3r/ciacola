package dev.sebastiano.ciacola.review

import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * A request that reaches the agent by push (Send, through the agent command) is a sign of life,
 * just like a wait or a resolve. Before, only those two wrote the heartbeat, so an agent working
 * on pushed requests read as "seen 8 min ago, not listening now".
 */
class ReviewPushPresenceTest {

    private fun comment(id: String, createdAt: String = "2026-12-04T10:00:00Z") = SlideReviewComment(
        id = id,
        sceneIndex = 0,
        frameIndex = 0,
        sceneCount = 1,
        frameCount = 1,
        sceneTitle = "",
        stageX = 0f,
        stageY = 0f,
        target = ReviewTargetHit(kind = "Text", label = "x"),
        note = "n",
        createdAt = createdAt,
    )

    private fun fakeAgentCommand(dir: Path, exitCode: Int): Path {
        val script = dir.resolve("fake-agent.sh")
        Files.writeString(script, "#!/bin/sh\nexit $exitCode\n")
        script.toFile().setExecutable(true)
        return script
    }

    private fun storeWithAgent(dir: Path, agentExitCode: Int): ReviewCommentStore {
        val bin = fakeAgentCommand(dir, agentExitCode).toString()
        val env = mapOf("CIACOLA_AGENTAPI_BIN" to bin, "CIACOLA_CONVERSATION_ID" to "conversation")
        val store = ReviewCommentStore(
            storyboardDir = dir.resolve(".storyboard"),
            workspaceRoot = dir,
            envProvider = { env[it] },
            systemPropertyProvider = { null },
            useWatchService = false,
        )
        Files.createDirectories(store.storyboardDir)
        return store
    }

    @Test
    fun aDeliveredPushShowsTheAgentWorkingOnIt() = runBlocking {
        val dir = Files.createTempDirectory("review-push-presence")
        val store = storeWithAgent(dir, agentExitCode = 0)
        try {
            val start = Instant.now()
            // The reported state: the last wait ended 8 minutes before the push.
            ReviewAgentHeartbeat.write(store.agentHeartbeatFile, start.minus(Duration.ofMinutes(8)), listening = false)
            assertTrue(store.readAgentStatus(start) is ReviewAgentStatus.Away)

            store.submitComment(comment("rc-1"), dispatchImmediate = true)
            store.submitComment(comment("rc-2"), dispatchImmediate = true)

            val beat = assertNotNull(ReviewAgentHeartbeat.read(store.agentHeartbeatFile))
            assertTrue(!assertNotNull(beat.seenAtInstant()).isBefore(start), "the push recorded a fresh beat")
            val status = store.readAgentStatus(Instant.now())
            assertEquals(2, (status as? ReviewAgentStatus.Working)?.requestCount, "status was $status")
        } finally {
            store.close()
        }
    }

    @Test
    fun aDeliveredPushKeepsARunningWaiterListening() = runBlocking {
        val dir = Files.createTempDirectory("review-push-presence")
        val store = storeWithAgent(dir, agentExitCode = 0)
        try {
            ReviewAgentHeartbeat.write(store.agentHeartbeatFile, Instant.now().minusSeconds(5), listening = true)

            store.submitComment(comment("rc-1"), dispatchImmediate = true)

            assertTrue(assertNotNull(ReviewAgentHeartbeat.read(store.agentHeartbeatFile)).listening)
        } finally {
            store.close()
        }
    }

    @Test
    fun aPushThatNobodyClosedDoesNotHideAnAgentThatIsWaiting() = runBlocking {
        val dir = Files.createTempDirectory("review-push-presence")
        val store = storeWithAgent(dir, agentExitCode = 0)
        try {
            store.submitComment(comment("rc-1", createdAt = Instant.now().toString()), dispatchImmediate = true)
            assertTrue(store.readAgentStatus(Instant.now()) is ReviewAgentStatus.Working)

            // The next day, an agent runs review-wait. It beats every 15 seconds for as long as it waits.
            val nextDay = Instant.now().plus(Duration.ofDays(1))
            ReviewAgentHeartbeat.write(store.agentHeartbeatFile, nextDay, listening = true)
            val now = nextDay.plusSeconds(5)
            val status = store.readAgentStatus(now)
            assertEquals(ReviewAgentStatus.Listening(nextDay), status)

            // The old request still shows in the label.
            val counts = reviewRequestCounts(store.comments, store.claimedIds, store.deliveringIds)
            assertEquals("Agent has 1 request", ReviewAgentSnapshot(status, now, counts).label())
        } finally {
            store.close()
        }
    }

    @Test
    fun aNewPushShowsTheAgentWorkingWhileItsWaiterRuns() = runBlocking {
        val dir = Files.createTempDirectory("review-push-presence")
        val store = storeWithAgent(dir, agentExitCode = 0)
        try {
            // The agent runs review-wait in the background and gets a request in its conversation.
            ReviewAgentHeartbeat.write(store.agentHeartbeatFile, Instant.now().minusSeconds(5), listening = true)
            store.submitComment(comment("rc-1", createdAt = Instant.now().toString()), dispatchImmediate = true)

            val status = store.readAgentStatus(Instant.now())
            assertEquals(1, (status as? ReviewAgentStatus.Working)?.requestCount, "status was $status")
        } finally {
            store.close()
        }
    }

    @Test
    fun aFailedPushIsNoSignOfLife() = runBlocking {
        val dir = Files.createTempDirectory("review-push-presence")
        val store = storeWithAgent(dir, agentExitCode = 1)
        try {
            val old = Instant.now().minus(Duration.ofMinutes(8))
            ReviewAgentHeartbeat.write(store.agentHeartbeatFile, old, listening = false)

            store.submitComment(comment("rc-1"), dispatchImmediate = true)

            assertEquals(
                ReviewAgentHeartbeat.Beat(old.toString(), listening = false),
                ReviewAgentHeartbeat.read(store.agentHeartbeatFile),
            )
            assertEquals(ReviewAgentStatus.Away(old), store.readAgentStatus(Instant.now()))
        } finally {
            store.close()
        }
    }
}
