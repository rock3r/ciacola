package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest

/** A held [AutoAdvanceController] (the screen is blanked) keeps its pending advance and runs it later. */
@OptIn(ExperimentalCoroutinesApi::class)
class AutoAdvanceControllerHoldTest {
    @Test
    fun aHeldAdvanceWaitsAndThenTakesItsWholeTimeAgain() = runTest {
        var advances = 0
        val controller = AutoAdvanceController(scope = this) { advances++ }
        controller.onForwardAdvanceArrived(autoAdvanceMs = 500)
        advanceTimeBy(400L)

        controller.isHeld = true
        advanceTimeBy(10_000L)
        assertEquals(0, advances, "nothing advances while held")

        controller.isHeld = false
        advanceTimeBy(499L)
        assertEquals(0, advances, "the whole wait starts again")
        advanceTimeBy(2L)
        assertEquals(1, advances)
    }

    @Test
    fun anArrivalWhileHeldAdvancesOnlyAfterwards() = runTest {
        var advances = 0
        val controller = AutoAdvanceController(scope = this) { advances++ }
        controller.isHeld = true
        controller.onForwardAdvanceArrived(autoAdvanceMs = 0)
        advanceTimeBy(1_000L)
        assertEquals(0, advances)

        controller.isHeld = false
        advanceTimeBy(1L)
        assertEquals(1, advances)
    }

    @Test
    fun navigationWhileHeldDropsTheAdvance() = runTest {
        var advances = 0
        val controller = AutoAdvanceController(scope = this) { advances++ }
        controller.onForwardAdvanceArrived(autoAdvanceMs = 500)
        controller.isHeld = true
        controller.onOtherNavigation()

        controller.isHeld = false
        assertFalse(controller.hasPendingAdvance)
        advanceTimeBy(1_000L)
        assertEquals(0, advances)
    }
}
