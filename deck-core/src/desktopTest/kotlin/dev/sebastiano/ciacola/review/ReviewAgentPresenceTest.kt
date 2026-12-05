package dev.sebastiano.ciacola.review

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyShortcut
import dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReviewAgentPresenceTest {

    private val now: Instant = Instant.parse("2026-12-04T10:00:00Z")

    private fun beat(secondsAgo: Long, listening: Boolean) =
        ReviewAgentHeartbeat.Beat(now.minusSeconds(secondsAgo).toString(), listening)

    private fun claim(id: String, minutesAgo: Long?) =
        ReviewClaim(id, minutesAgo?.let { now.minus(Duration.ofMinutes(it)).toString() })

    @Test
    fun noHeartbeatAndNoClaimsIsNotSeen() {
        assertEquals(ReviewAgentStatus.NotSeen, reviewAgentStatus(null, emptyList(), now))
        assertEquals("No agent", ReviewAgentStatus.NotSeen.shortLabel(now))
    }

    @Test
    fun aFreshListeningBeatIsListening() {
        val status = reviewAgentStatus(beat(10, listening = true), emptyList(), now)
        assertEquals(ReviewAgentStatus.Listening(now.minusSeconds(10)), status)
        assertEquals("Agent listening", status.shortLabel(now))
    }

    @Test
    fun aListeningBeatStampedSlightlyInTheFutureStillCountsAsFresh() {
        val status = reviewAgentStatus(beat(-2, listening = true), emptyList(), now)
        assertTrue(status is ReviewAgentStatus.Listening)
    }

    @Test
    fun aStaleListeningBeatMeansTheWaiterIsGone() {
        // A killed waiter cannot clear its own flag: age alone has to say it is gone.
        val status = reviewAgentStatus(beat(5 * 60, listening = true), emptyList(), now)
        assertEquals(ReviewAgentStatus.Away(now.minusSeconds(300)), status)
        assertEquals("Agent seen 5 min ago", status.shortLabel(now))
    }

    @Test
    fun aFreshBeatThatIsNotListeningIsSeenButNotListening() {
        // What a wait that just returned, or a resolve, leaves behind.
        val status = reviewAgentStatus(beat(3, listening = false), emptyList(), now)
        assertEquals(ReviewAgentStatus.Away(now.minusSeconds(3)), status)
        assertEquals("Agent seen just now", status.shortLabel(now))
    }

    @Test
    fun theFreshnessBoundaryIsInclusive() {
        val edge = ReviewAgentHeartbeat.FRESH_FOR.seconds
        assertTrue(reviewAgentStatus(beat(edge, listening = true), emptyList(), now) is ReviewAgentStatus.Listening)
        assertTrue(reviewAgentStatus(beat(edge + 1, listening = true), emptyList(), now) is ReviewAgentStatus.Away)
    }

    @Test
    fun recentClaimsOnOpenRequestsMeanTheAgentIsWorking() {
        // Working wins over listening: while it works, nothing is waiting for the next request.
        val claims = listOf(claim("a", minutesAgo = 2), claim("b", minutesAgo = 1))
        val status = reviewAgentStatus(beat(5 * 60, listening = false), claims, now)
        assertEquals(ReviewAgentStatus.Working(2, now.minus(Duration.ofMinutes(1))), status)
        assertEquals("Agent working", status.shortLabel(now))
        assertEquals(
            "Your coding agent is working on 2 requests. It picks up new requests when it finishes.",
            status.explanation(now),
        )
    }

    @Test
    fun claimsWithoutTimesAreReportedAsWorkInProgress() {
        val status = reviewAgentStatus(null, listOf(claim("legacy", minutesAgo = null)), now)
        assertEquals(ReviewAgentStatus.Working(1, null), status)
    }

    @Test
    fun oldClaimsWithNoSignOfLifeAreAwayAndSayWhatIsStillHeld() {
        val status = reviewAgentStatus(beat(2 * 3600, listening = false), listOf(claim("a", minutesAgo = 90)), now)
        assertEquals(ReviewAgentStatus.Away(now.minus(Duration.ofMinutes(90)), heldCount = 1), status)
        assertEquals("Agent seen 1 h ago", status.shortLabel(now))
        assertTrue("1 request it took is still open" in status.explanation(now))
    }

    @Test
    fun oldClaimsDoNotHideAnAgentThatIsListeningAgain() {
        val status = reviewAgentStatus(beat(5, listening = true), listOf(claim("leftover", minutesAgo = 120)), now)
        assertEquals(ReviewAgentStatus.Listening(now.minusSeconds(5)), status)
    }

    @Test
    fun userFacingCopyAvoidsProtocolWords() {
        val statuses = listOf(
            ReviewAgentStatus.NotSeen,
            ReviewAgentStatus.Listening(now),
            ReviewAgentStatus.Working(1, now),
            ReviewAgentStatus.Away(now.minusSeconds(600), heldCount = 2),
        )
        for (status in statuses) {
            val copy = (status.shortLabel(now) + " " + status.explanation(now) + " " + REVIEW_AGENT_CONNECT_HINT).lowercase()
            for (word in listOf("queue", "claim", "heartbeat", "gradle", "reviewwait")) {
                assertFalse(word in copy, "'$word' in: $copy")
            }
        }
    }

    @Test
    fun relativeAgeReadsPlainly() {
        assertEquals("just now", relativeAge(now.minusSeconds(59), now))
        assertEquals("1 min ago", relativeAge(now.minusSeconds(60), now))
        assertEquals("2 h ago", relativeAge(now.minusSeconds(2 * 3600), now))
        assertEquals("1 day ago", relativeAge(now.minusSeconds(86_400), now))
        assertEquals("3 days ago", relativeAge(now.minusSeconds(3 * 86_400), now))
    }

    @Test
    fun heartbeatRoundTripsAndAnUnreadableOneIsNoBeat() {
        val dir = Files.createTempDirectory("agent-heartbeat")
        val file = dir.resolve(ReviewAgentHeartbeat.FILE_NAME)
        assertNull(ReviewAgentHeartbeat.read(file), "no file is no beat")

        assertTrue(ReviewAgentHeartbeat.write(file, now, listening = true))
        assertEquals(ReviewAgentHeartbeat.Beat(now.toString(), listening = true), ReviewAgentHeartbeat.read(file))

        Files.writeString(file, "{ not json")
        assertNull(ReviewAgentHeartbeat.read(file), "a garbled beat is no beat, not a crash")
        Files.writeString(file, "")
        assertNull(ReviewAgentHeartbeat.read(file))
    }

    @Test
    fun requestsPushedToTheAgentCountAsWorkNotAsAnAgentThatIsGone() {
        // The reported case: the last wait ended 8 minutes ago, then the agent's conversation
        // accepted two pushed requests, which touched the beat.
        val status = reviewAgentStatus(beat(2, listening = false), emptyList(), now, pushedCount = 2)
        assertEquals(ReviewAgentStatus.Working(2, now.minusSeconds(2)), status)
        assertEquals("Agent working", status.shortLabel(now))
    }

    @Test
    fun pushedRequestsAddToClaimedOnes() {
        val status = reviewAgentStatus(beat(2, listening = false), listOf(claim("a", minutesAgo = 1)), now, pushedCount = 2)
        assertEquals(3, (status as ReviewAgentStatus.Working).requestCount)
    }

    @Test
    fun anOldClaimDoesNotHideAFreshPush() {
        // A claim from an earlier session, older than the working window, and a push just now.
        val status = reviewAgentStatus(
            beat(2, listening = false),
            listOf(claim("leftover", minutesAgo = 120)),
            now,
            pushedCount = 2,
        )
        assertEquals(ReviewAgentStatus.Working(2, now.minusSeconds(2)), status)
    }

    @Test
    fun pushedRequestsWithNoRecentSignOfLifeReadAsAway() {
        val old = 2 * 3600L
        assertEquals(
            ReviewAgentStatus.Away(now.minusSeconds(old)),
            reviewAgentStatus(beat(old, listening = false), emptyList(), now, pushedCount = 1),
        )
        assertEquals(ReviewAgentStatus.NotSeen, reviewAgentStatus(null, emptyList(), now, pushedCount = 1))
    }

    @Test
    fun touchRecordsASignOfLifeWithoutHidingARunningWaiter() {
        val dir = Files.createTempDirectory("agent-heartbeat")
        val file = dir.resolve(ReviewAgentHeartbeat.FILE_NAME)

        assertTrue(ReviewAgentHeartbeat.touch(file, now))
        assertEquals(ReviewAgentHeartbeat.Beat(now.toString(), listening = false), ReviewAgentHeartbeat.read(file))

        ReviewAgentHeartbeat.write(file, now.minusSeconds(10), listening = true)
        ReviewAgentHeartbeat.touch(file, now)
        assertEquals(
            ReviewAgentHeartbeat.Beat(now.toString(), listening = true),
            ReviewAgentHeartbeat.read(file),
            "a waiter that beat 10 s ago is still running",
        )

        ReviewAgentHeartbeat.write(file, now.minusSeconds(8 * 60), listening = true)
        ReviewAgentHeartbeat.touch(file, now)
        assertEquals(
            ReviewAgentHeartbeat.Beat(now.toString(), listening = false),
            ReviewAgentHeartbeat.read(file),
            "a waiter silent for 8 min is gone",
        )
    }

    @Test
    fun aHeartbeatThatCannotBeWrittenReportsFalseInsteadOfThrowing() {
        val dir = Files.createTempDirectory("agent-heartbeat")
        // A non-empty directory where the file should be: the atomic replace fails.
        val file = Files.createDirectories(dir.resolve(ReviewAgentHeartbeat.FILE_NAME))
        Files.writeString(file.resolve("keep"), "x")
        assertFalse(ReviewAgentHeartbeat.write(file, now, listening = true))
    }

    @Test
    fun askAgentMenuEntryCallsTheRequesterWithTheElement() {
        val asked = mutableListOf<String?>()
        val requester = ReviewAgentRequester { asked += it; true }
        val keymap = StudioKeymap(isMac = true)

        val entry = askAgentContextMenuEntry(requester, "s1:title", keymap)!!
        assertEquals("Ask Agent…", entry.label)
        assertEquals(keymap.shortcutText(StudioActions.AskAgent), entry.shortcutHint)
        entry.onClick()
        assertEquals(listOf<String?>("s1:title"), asked)

        assertNull(askAgentContextMenuEntry(null, "s1:title", keymap), "no requester, no row")
    }

    @Test
    fun withAskAgentEntryAppendsBehindADividerOnlyWhenThereIsARequester() {
        val existing = listOf<CiacolaContextMenuEntry>(CiacolaContextMenuEntry.Action("Delete") {})
        assertEquals(existing, withAskAgentEntry(existing, null, "n"))

        val joined = withAskAgentEntry(existing, { true }, "n")
        assertEquals(3, joined.size)
        assertEquals(CiacolaContextMenuEntry.Divider, joined[1])
        assertEquals(StudioActions.AskAgent.title, (joined[2] as CiacolaContextMenuEntry.Action).label)

        // An empty surface menu gets just the one row, with no stray divider.
        assertEquals(1, withAskAgentEntry(emptyList(), { true }, "n").size)
    }

    @Test
    fun askAgentIsBoundToTheCommentChordOnEveryOs() {
        // Next to Add Comment (⌘M / Ctrl+M). Compared as strokes: the display text follows the host OS.
        assertEquals(
            KeyShortcut(Key.M, meta = true, alt = true),
            StudioKeymap(isMac = true).keyShortcut(StudioActions.AskAgent),
        )
        assertEquals(
            KeyShortcut(Key.M, ctrl = true, alt = true),
            StudioKeymap(isMac = false).keyShortcut(StudioActions.AskAgent),
        )
    }
}
