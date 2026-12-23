package dev.sebastiano.ciacola.review

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Review feedback shows in place (pin, popup, agent status), with one primary action at most. */
class ReviewInPlaceFeedbackTest {

    private val now: Instant = Instant.parse("2026-12-04T10:00:00Z")

    // --- Pin popup actions ---

    @Test
    fun anAppliedCommentOffersOnlyResolve() {
        val actions = pinActionsFor(ReviewCommentStatus.Applied, claimed = false, pushAvailable = true, agentConfigured = true)
        assertEquals(PinActions(PinAction.Resolve, emptyList()), actions)
    }

    @Test
    fun retryIsTheOnlyPrimaryAndOnlyAfterAFailedSend() {
        val failed = pinActionsFor(ReviewCommentStatus.Failed, claimed = false, pushAvailable = true, agentConfigured = true)
        assertEquals(PinAction.Retry, failed.primary)
        assertEquals(listOf(PinAction.MarkApplied, PinAction.Discard), failed.overflow)

        for (status in listOf(ReviewCommentStatus.Queued, ReviewCommentStatus.Applying)) {
            val actions = pinActionsFor(status, claimed = false, pushAvailable = true, agentConfigured = true)
            assertNull(actions.primary, "$status has no primary button")
            assertFalse(PinAction.Retry in actions.overflow, "$status offers no Retry")
        }
    }

    @Test
    fun aFailedSendWithNowhereToSendOffersNoRetry() {
        val noPush = pinActionsFor(ReviewCommentStatus.Failed, claimed = false, pushAvailable = false, agentConfigured = true)
        assertNull(noPush.primary)
        val unconfigured = pinActionsFor(ReviewCommentStatus.Failed, claimed = false, pushAvailable = true, agentConfigured = false)
        assertNull(unconfigured.primary)
        assertEquals(PinAction.SetAgent, unconfigured.overflow.first())
    }

    @Test
    fun aWaitingCommentKeepsSendingInTheOverflow() {
        val actions = pinActionsFor(ReviewCommentStatus.Queued, claimed = false, pushAvailable = true, agentConfigured = true)
        assertEquals(listOf(PinAction.SendNow, PinAction.MarkApplied, PinAction.Discard), actions.overflow)
        val noPush = pinActionsFor(ReviewCommentStatus.Queued, claimed = false, pushAvailable = false, agentConfigured = false)
        assertEquals(listOf(PinAction.MarkApplied, PinAction.Discard), noPush.overflow)
    }

    @Test
    fun aCommentAnAgentTookHasNothingToPressOnlyWaysOut() {
        for (status in listOf(ReviewCommentStatus.Queued, ReviewCommentStatus.Applying, ReviewCommentStatus.Failed)) {
            val actions = pinActionsFor(status, claimed = true, pushAvailable = true, agentConfigured = true)
            assertNull(actions.primary)
            assertEquals(listOf(PinAction.TakeBack, PinAction.MarkApplied, PinAction.Discard), actions.overflow)
        }
    }

    @Test
    fun actionLabelsArePlain() {
        for (action in PinAction.entries) {
            val label = action.label.lowercase()
            for (word in listOf("queue", "claim", "release", "#")) {
                assertFalse(word in label, "'$word' in ${action.label}")
            }
        }
    }

    // --- Agent status label with the request counts merged in ---

    private fun snapshot(status: ReviewAgentStatus, requests: ReviewRequestCounts = ReviewRequestCounts()) =
        ReviewAgentSnapshot(status, now, requests)

    @Test
    fun theAgentStatusCarriesTheRequestCounts() {
        assertEquals("No agent", snapshot(ReviewAgentStatus.NotSeen).label())
        assertEquals("No agent, 1 waiting", snapshot(ReviewAgentStatus.NotSeen, ReviewRequestCounts(waiting = 1)).label())
        assertEquals(
            "Agent working on 1 request",
            snapshot(ReviewAgentStatus.Working(1, now), ReviewRequestCounts(withAgent = 1)).label(),
        )
        assertEquals(
            "Agent working on 2 requests, 1 waiting",
            snapshot(ReviewAgentStatus.Working(2, now), ReviewRequestCounts(waiting = 1, withAgent = 2)).label(),
        )
        // Pushed to a conversation, so no claim and no heartbeat: the agent still has it.
        assertEquals(
            "Agent has 1 request",
            snapshot(ReviewAgentStatus.NotSeen, ReviewRequestCounts(withAgent = 1)).label(),
        )
        assertEquals("Sending to agent…", snapshot(ReviewAgentStatus.Listening(now), ReviewRequestCounts(sending = 1, withAgent = 1)).label())
        assertEquals(
            "Agent listening, 1 needs attention",
            snapshot(ReviewAgentStatus.Listening(now), ReviewRequestCounts(needsAttention = 1, waiting = 2)).label(),
        )
    }

    @Test
    fun anAgentAwayIsNotDescribedAsHoldingRequestsLive() {
        val away = ReviewAgentStatus.Away(now.minusSeconds(600), heldCount = 1)
        assertEquals("Agent seen 10 min ago", snapshot(away, ReviewRequestCounts(withAgent = 1)).label())
    }

    @Test
    fun theStatusCopyAvoidsIdsAndProtocolWords() {
        val samples = listOf(
            snapshot(ReviewAgentStatus.NotSeen, ReviewRequestCounts(waiting = 2)),
            snapshot(ReviewAgentStatus.Working(1, now), ReviewRequestCounts(withAgent = 1, needsAttention = 1)),
            snapshot(ReviewAgentStatus.Away(now.minusSeconds(60), 1), ReviewRequestCounts(withAgent = 1)),
        )
        for (sample in samples) {
            val copy = (sample.label() + " " + sample.explanation()).lowercase()
            for (word in listOf("queue", "claim", "#", "with the agent")) {
                assertFalse(word in copy, "'$word' in: $copy")
            }
        }
    }

    @Test
    fun requestCountsFollowTheHudRules() {
        fun c(id: String, status: ReviewCommentStatus) = SlideReviewComment(
            id = id, sceneIndex = 0, frameIndex = 0, sceneCount = 1, frameCount = 1, stageX = 0f, stageY = 0f,
            target = ReviewTargetHit(kind = "Text", label = "x"), note = "n", status = status,
            createdAt = "2026-12-04T10:00:00Z",
        )
        val comments = listOf(
            c("waiting", ReviewCommentStatus.Queued),
            c("failedSend", ReviewCommentStatus.Failed),
            c("taken", ReviewCommentStatus.Queued),
            c("pushed", ReviewCommentStatus.Applying),
            c("cannotDo", ReviewCommentStatus.Failed),
            c("done", ReviewCommentStatus.Applied),
        )
        val counts = reviewRequestCounts(comments, claimedIds = listOf("taken", "cannotDo"), deliveringIds = listOf("pushed"))
        assertEquals(ReviewRequestCounts(waiting = 2, withAgent = 2, sending = 1, needsAttention = 1), counts)
    }

    // --- Notices: only what went wrong is shown, in plain words ---

    @Test
    fun onlyFailuresAndRefusedSendsAreShown() {
        val shown = ReviewNoticeKind.entries.filter { it.isShown }
        assertEquals(listOf(ReviewNoticeKind.Failed, ReviewNoticeKind.AlreadyTaken), shown)
    }

    @Test
    fun shownNoticesUsePlainWords() {
        val texts = listOf(
            alreadyWithAnAgentNotice(listOf(1)),
            alreadyWithAnAgentNotice(listOf(1, 2)),
            queueBusyNotice(commentNotSavedNotice().first),
            takeBackFailedNotice(),
            agentConnectionNotSavedNotice(),
            sendFailureBusyNotice(count = 1),
            sendFailureBusyNotice(count = 2),
            deliveryFailedNotice(listOf(3), ""),
            commentNotSavedNotice(),
            clearAppliedFailedNotice(),
            discardFailedNotice(),
            restoreFailedNotice(),
            markAppliedFailedNotice(),
            sendNotStartedNotice(count = 1),
            sendNotStartedNotice(count = 2),
            sendFailureNotSavedNotice(count = 1),
            sendFailureNotSavedNotice(count = 2),
        )
        for ((title, detail) in texts) {
            val copy = "$title $detail".lowercase()
            for (word in listOf("queue", "claim", "#", "/tmp")) {
                assertFalse(word in copy, "'$word' in: $copy")
            }
        }
        assertTrue(deliveryFailedNotice(listOf(3), "agentapi exited with 1").second.contains("exited with 1"))
    }
}
