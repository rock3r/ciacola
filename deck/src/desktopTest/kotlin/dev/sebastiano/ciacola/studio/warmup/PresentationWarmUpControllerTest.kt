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
        assertEquals(units.size, controller.schedule(units).queued)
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
        val scheduled = controller.schedule(edited)
        // Segment 1 crosses into slide 1; segments 2 and 3 (the final rest) are inside it.
        assertEquals(listOf(1, 2, 3), controller.pending.map { it.segment })
        assertEquals(WarmUpSchedule(total = 4, kept = 1, queued = 3, changed = 3), scheduled)
        assertEquals(4, controller.progress?.totalUnits, "the progress counts the whole plan")
        assertEquals(1, controller.progress?.completedUnits, "the unchanged unit stays counted")

        assertEquals(0, controller.schedule(plan(slide1 = "v2").filter { it.segment == 0 }).queued)
        assertEquals(WarmUpPhase.Ready, controller.phase, "nothing new to draw means ready at once")
    }

    @Test
    fun `nothing changed means ready without any work`() {
        val controller = PresentationWarmUpController()
        val units = plan()
        controller.schedule(units)
        units.forEach { controller.completeUnit(it, 1L) }
        assertEquals(0, controller.schedule(plan()).queued)
        assertEquals(WarmUpPhase.Ready, controller.phase)
        assertEquals(100, controller.progress?.percent)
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
        assertEquals(units.size, controller.schedule(units).queued)
    }

    @Test
    fun `a hold then a resume keeps the finished units and goes on from the stopped point`() {
        val controller = PresentationWarmUpController()
        val units = plan()
        controller.schedule(units)
        controller.completeUnit(units[0], 10_000_000L)
        controller.completeUnit(units[1], 10_000_000L)

        // Input arrives while the third unit is half drawn.
        val third = units[2]
        controller.heldByActivity = true
        controller.pauseUnit(third, pointsDone = 2, activeNanos = 5_000_000L)
        assertFalse(controller.canRun)
        assertEquals(2, controller.progress?.completedUnits, "a hold keeps the finished units")

        controller.heldByActivity = false
        assertTrue(controller.canRun)
        assertEquals(third, controller.nextUnit, "the stopped unit is next")
        assertEquals(2, controller.resumePoint(third), "it goes on from its third point")
        assertEquals(0, controller.resumePoint(units[3]), "other units start from their first point")

        controller.completeUnit(third, 5_000_000L)
        assertEquals(3, controller.progress?.completedUnits)
        assertEquals(0, controller.resumePoint(third), "a finished unit has no resume point")
        assertEquals(10_000_000L, controller.progress?.meanUnitNanos, "both parts of the stopped unit count")
    }

    @Test
    fun `an edit holds the work until the new plan arrives`() {
        val controller = PresentationWarmUpController()
        controller.onContentChanged()
        assertFalse(controller.awaitingPlan, "nothing to hold before the first plan")

        val units = plan()
        controller.schedule(units)
        controller.onContentChanged()
        assertTrue(controller.awaitingPlan)
        assertFalse(controller.canRun, "queued units may describe the old slides")

        controller.schedule(plan(slide1 = "v2"))
        assertFalse(controller.awaitingPlan)
        assertTrue(controller.canRun)
    }

    @Test
    fun `progress never falls back to 0 when the same plan is scheduled again`() {
        val controller = PresentationWarmUpController()
        val units = plan()
        controller.schedule(units)
        controller.completeUnit(units[0], 10_000_000L)
        controller.completeUnit(units[1], 10_000_000L)
        val before = checkNotNull(controller.progress).percent
        assertEquals(50, before)

        repeat(3) {
            controller.onContentChanged()
            val scheduled = controller.schedule(plan())
            assertEquals(WarmUpSchedule(total = 4, kept = 2, queued = 2, changed = 0), scheduled)
            assertEquals(before, controller.progress?.percent, "a reschedule keeps the progress")
            assertTrue(controller.progress?.etaMillis != null, "a reschedule keeps the time estimate")
        }
    }

    @Test
    fun `an edit to one slide lowers the progress only by that slide's share`() {
        val controller = PresentationWarmUpController()
        val units = plan()
        controller.schedule(units)
        units.forEach { controller.completeUnit(it, 1L) }
        assertEquals(100, controller.progress?.percent)

        // Slide 1 changes: its three units are queued again, segment 0 stays warm.
        controller.schedule(plan(slide1 = "v2"))
        assertEquals(25, controller.progress?.percent)
        assertEquals(1, controller.progress?.completedUnits)
    }

    @Test
    fun `progress is cumulative across plans`() {
        val controller = PresentationWarmUpController()
        val units = plan()
        controller.schedule(units)
        controller.completeUnit(units[0], 1L)

        // A new plan in a different order (the user moved to another slide) keeps the count.
        controller.schedule(units.reversed())
        assertEquals(1, controller.progress?.completedUnits)
        assertEquals(units.size - 1, controller.pending.size)
        controller.completeUnit(controller.nextUnit!!, 1L)
        assertEquals(2, controller.progress?.completedUnits)

        controller.schedule(units)
        assertEquals(2, controller.progress?.completedUnits)
        controller.pending.toList().forEach { controller.completeUnit(it, 1L) }
        assertEquals(units.size, controller.progress?.completedUnits)
        assertEquals(100, controller.progress?.percent)
        assertEquals(WarmUpPhase.Ready, controller.phase)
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
