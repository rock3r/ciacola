package dev.sebastiano.ciacola.studio.warmup

import androidx.compose.runtime.snapshots.Snapshot
import dev.bnorm.storyboard.easel.Animatic
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield

class PresentationWarmUpControllerTest {
    private val states = listOf(
        Animatic.StateDescriptor(0, 0, 0, isBoundaryStart = false, isBoundaryEnd = false),
        Animatic.StateDescriptor(1, 0, 1, isBoundaryStart = false, isBoundaryEnd = true),
        Animatic.StateDescriptor(2, 1, 0, isBoundaryStart = true, isBoundaryEnd = false),
        Animatic.StateDescriptor(3, 1, 1, isBoundaryStart = false, isBoundaryEnd = false),
    )

    private fun plan(slide1: String = "v1") =
        PresentationWarmUpPlanner.plan(states, sceneKey = { if (it == 1) "slide-1-$slide1" else "slide-$it" })

    @Test
    fun `starts idle and cannot run`() {
        val controller = PresentationWarmUpController()
        assertEquals(WarmUpPhase.Idle, controller.phase)
        assertFalse(controller.canRun)
        assertNull(controller.nextUnit)
        assertNull(controller.progress)
    }

    @Test
    fun `schedule queues every unit and completing them all makes the presentation ready`() {
        val controller = PresentationWarmUpController()
        val units = plan()
        assertEquals(units.size, controller.schedule(units))
        assertEquals(WarmUpPhase.Warming, controller.phase)
        assertTrue(controller.canRun)

        units.forEachIndexed { i, unit ->
            assertEquals(unit, controller.nextUnit)
            controller.completeUnit(unit, activeNanos = 10_000_000L)
            assertEquals(i + 1, controller.progress?.completedUnits)
        }
        assertEquals(WarmUpPhase.Ready, controller.phase)
        assertFalse(controller.canRun)
        assertEquals(100, controller.progress?.percent)
        assertEquals(units.size, controller.warmedCount)
    }

    @Test
    fun `after an edit only the units that touch the changed slide are scheduled again`() {
        val controller = PresentationWarmUpController()
        plan().forEach { controller.schedule(listOf(it)); controller.completeUnit(it, 1L) }

        val edited = plan(slide1 = "v2")
        val queued = controller.schedule(edited)
        // Segment 1 crosses into slide 1; segments 2 and 3 (the final rest) are inside it.
        assertEquals(listOf(1, 2, 3), controller.pending.map { it.segment })
        assertEquals(3, queued)
        assertEquals(3, controller.progress?.totalUnits)

        assertEquals(0, controller.schedule(plan(slide1 = "v2").filter { it.segment == 0 }))
        assertEquals(WarmUpPhase.Ready, controller.phase, "nothing new to draw means ready at once")
    }

    @Test
    fun `nothing changed means ready without any work`() {
        val controller = PresentationWarmUpController()
        val units = plan()
        controller.schedule(units)
        units.forEach { controller.completeUnit(it, 1L) }
        assertEquals(0, controller.schedule(plan()))
        assertEquals(WarmUpPhase.Ready, controller.phase)
    }

    @Test
    fun `pause, activity and presenting each hold the work`() {
        val controller = PresentationWarmUpController()
        controller.schedule(plan())
        assertTrue(controller.canRun)

        controller.togglePause()
        assertTrue(controller.userPaused)
        assertFalse(controller.canRun)
        controller.togglePause()
        assertTrue(controller.canRun)

        controller.heldByActivity = true
        assertFalse(controller.canRun)
        controller.heldByActivity = false

        controller.presenting = true
        assertFalse(controller.canRun, "the warm-up never runs while presenting")
        controller.presenting = false
        assertTrue(controller.canRun)
    }

    @Test
    fun `a unit completed after a reschedule does not count against the new pass`() {
        val controller = PresentationWarmUpController()
        val units = plan()
        controller.schedule(units)
        val stale = units.first()
        controller.schedule(units.drop(1))
        controller.completeUnit(stale, 1L)
        assertEquals(0, controller.progress?.completedUnits)
        assertEquals(units.size - 1, controller.pending.size)
        assertEquals(1, controller.warmedCount, "the drawn unit is still remembered")
    }

    @Test
    fun `reset forgets every drawn unit`() {
        val controller = PresentationWarmUpController()
        val units = plan()
        controller.schedule(units)
        controller.completeUnit(units.first(), 1L)
        controller.togglePause()
        controller.reset()
        assertEquals(WarmUpPhase.Idle, controller.phase)
        assertFalse(controller.userPaused)
        assertEquals(0, controller.warmedCount)
        assertEquals(units.size, controller.schedule(units))
    }

    @Test
    fun `awaitCanRun waits while held and returns false once nothing is left`() = runBlocking {
        val controller = PresentationWarmUpController()
        val units = plan()
        controller.schedule(units)
        controller.heldByActivity = true
        val waiting = async { controller.awaitCanRun() }
        repeat(5) { yield() }
        assertFalse(waiting.isCompleted)
        controller.heldByActivity = false
        // Studio's recomposer sends these; a plain test has to send them itself.
        Snapshot.sendApplyNotifications()
        assertTrue(withTimeout(2_000) { waiting.await() })

        units.forEach { controller.completeUnit(it, 1L) }
        assertFalse(withTimeout(2_000) { controller.awaitCanRun() })
    }
}
