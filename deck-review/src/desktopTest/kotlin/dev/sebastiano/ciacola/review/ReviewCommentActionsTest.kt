package dev.sebastiano.ciacola.review

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** One action model for a comment's pin popup and panel card (#198), and the Review mode hint (#197). */
class ReviewCommentActionsTest {

    @Test
    fun everyCommentOffersAtMostOneButtonAndSentenceCaseLabels() {
        for (status in ReviewCommentStatus.entries) {
            for (claimed in listOf(false, true)) {
                for (push in listOf(false, true)) {
                    for (configured in listOf(false, true)) {
                        val actions = pinActionsFor(status, claimed, push, configured)
                        for (action in listOfNotNull(actions.primary) + actions.overflow) {
                            assertTrue(
                                action.label.split(' ').drop(1).none { it.first().isUpperCase() },
                                "'${action.label}' is not sentence case",
                            )
                        }
                        assertFalse(actions.primary in actions.overflow)
                    }
                }
            }
        }
    }

    @Test
    fun aWaitingCommentKeepsSendNowInMore() {
        val waiting = pinActionsFor(ReviewCommentStatus.Queued, claimed = false, pushAvailable = true, agentConfigured = true)
        assertNull(waiting.primary, "The panel toolbar holds Send now for every waiting comment")
        assertEquals(PinAction.SendNow, waiting.overflow.first())
        assertEquals("Send now", PinAction.SendNow.label)
    }

    @Test
    fun theReviewModeHintGivesWayOnceTheSlideHasComments() {
        assertEquals(reviewCommentHint(reviewModeActive = true), reviewModeHudHint(inspectOn = true, slideHasComments = false))
        assertNull(reviewModeHudHint(inspectOn = true, slideHasComments = true))
        assertTrue(reviewModeHudHint(inspectOn = false, slideHasComments = true).orEmpty().startsWith("Inspect is off"))
    }
}
