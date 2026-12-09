package dev.sebastiano.ciacola.studio.warmup

import dev.bnorm.storyboard.easel.Animatic
import dev.sebastiano.ciacola.studio.StudioMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WarmUpHoldPolicyTest {

    private fun WarmUpHoldPolicy.holds(mode: StudioMode, selection: Boolean, gesture: Boolean = false): Boolean =
        holds(mode, { selection }, { gesture })

    @Test
    fun `Studio holds the warm-up for nothing by default`() {
        assertEquals(WarmUpHoldPolicy.None, STUDIO_WARM_UP_HOLD_POLICY)
        assertEquals(WarmUpHoldPolicy.None, PresentationWarmUpController().holdPolicy)
    }

    @Test
    fun `None never holds`() {
        for (mode in StudioMode.entries) {
            for (selection in listOf(false, true)) {
                for (gesture in listOf(false, true)) {
                    assertFalse(WarmUpHoldPolicy.None.holds(mode, selection, gesture), "$mode, $selection, $gesture")
                }
            }
        }
    }

    @Test
    fun `EditSelection holds only with a selection in Edit mode`() {
        val policy = WarmUpHoldPolicy.EditSelection
        assertTrue(policy.holds(StudioMode.Edit, selection = true))
        assertFalse(policy.holds(StudioMode.Edit, selection = false), "no selection")
        assertFalse(policy.holds(StudioMode.Review, selection = true), "Review")
        assertFalse(policy.holds(StudioMode.Present, selection = true), "Present")
        assertFalse(policy.holds(StudioMode.Edit, selection = false, gesture = true), "a gesture alone")
    }

    @Test
    fun `ActiveGesture holds only while a gesture is open`() {
        val policy = WarmUpHoldPolicy.ActiveGesture
        for (mode in StudioMode.entries) {
            assertTrue(policy.holds(mode, selection = false, gesture = true), "$mode with a gesture")
            assertFalse(policy.holds(mode, selection = true, gesture = false), "$mode with a selection only")
        }
    }

    @Test
    fun `None reads no Studio state, so nothing it could watch changes the warm-up`() {
        var reads = 0
        WarmUpHoldPolicy.None.holds(StudioMode.Edit, { reads++; true }, { reads++; true })
        assertEquals(0, reads)
        WarmUpHoldPolicy.EditSelection.holds(StudioMode.Edit, { reads++; true }, { error("gesture is not read") })
        assertEquals(1, reads)
    }

    @Test
    fun `the status says Waiting while you edit only for a policy hold`() {
        val controller = PresentationWarmUpController()
        val states = listOf(
            Animatic.StateDescriptor(0, 0, 0, isBoundaryStart = false, isBoundaryEnd = false),
            Animatic.StateDescriptor(1, 0, 1, isBoundaryStart = false, isBoundaryEnd = true),
        )
        controller.schedule(PresentationWarmUpPlanner.plan(states, sceneKey = { "slide-$it" }))
        assertFalse(warmUpStatusText(controller).contains("Waiting while you edit"))

        controller.onContentChanged()
        assertTrue(controller.awaitingPlan)
        assertFalse(warmUpStatusText(controller).contains("Waiting while you edit"), "a re-plan is not a hold")
        assertTrue(warmUpStatusText(controller).contains("Updating after your changes"))

        controller.heldByPolicy = true
        assertTrue(warmUpStatusText(controller).contains("Waiting while you edit"))
        assertFalse(controller.canRun)
        controller.heldByPolicy = false
    }
}
