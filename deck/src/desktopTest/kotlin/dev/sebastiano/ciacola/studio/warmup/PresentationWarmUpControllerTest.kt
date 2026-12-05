package dev.sebastiano.ciacola.studio.warmup

import dev.bnorm.storyboard.Storyboard
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PresentationWarmUpControllerTest {
    private val units = (0 until 3).map { i ->
        WarmUpUnit(i, 0, i, 0, i + 1, PresentationWarmUpPlanner.DefaultFractions)
    }
    private val start = Storyboard.Index(0, 1)

    @Test
    fun `a run covers the stage until every unit is drawn`() {
        val controller = PresentationWarmUpController()
        assertTrue(controller.begin(units, start))
        assertEquals(WarmUpPhase.Running, controller.phase)
        assertTrue(controller.isCovering)

        units.forEach { controller.completeUnit(it, 1_000_000L) }

        assertEquals(WarmUpPhase.Finished, controller.phase)
        assertFalse(controller.isCovering)
        assertEquals(100, controller.progress?.percent)
        assertEquals(setOf(0, 1, 2), controller.warmedSegments)
    }

    @Test
    fun `an empty plan finishes at once`() {
        val controller = PresentationWarmUpController()
        assertTrue(controller.begin(emptyList(), start))
        assertEquals(WarmUpPhase.Finished, controller.phase)
        assertFalse(controller.isCovering)
    }

    @Test
    fun `begin is refused while a run covers the stage`() {
        val controller = PresentationWarmUpController()
        controller.begin(units, start)
        assertFalse(controller.begin(units.take(1), Storyboard.Index(1, 0)))
        assertEquals(units, controller.plan)
        assertEquals(start, controller.startIndex)
    }

    @Test
    fun `pause and resume keep the notice up`() {
        val controller = PresentationWarmUpController()
        controller.begin(units, start)
        controller.togglePause()
        assertEquals(WarmUpPhase.Paused, controller.phase)
        assertTrue(controller.isCovering)
        controller.togglePause()
        assertEquals(WarmUpPhase.Running, controller.phase)
    }

    @Test
    fun `present now stops the run and returns the stage to the start beat once`() {
        val controller = PresentationWarmUpController()
        val calls = mutableListOf<Storyboard.Index?>()
        controller.onPresentNow = { calls += it }
        controller.begin(units, start)
        controller.completeUnit(units[0], 1L)
        controller.pause()

        assertTrue(controller.presentNow())
        assertFalse(controller.presentNow())

        assertEquals(listOf<Storyboard.Index?>(start), calls)
        assertEquals(WarmUpPhase.Stopped, controller.phase)
        assertFalse(controller.isCovering)
        assertEquals(setOf(0), controller.warmedSegments)
    }

    @Test
    fun `a start between two build steps is not a navigation`() {
        val controller = PresentationWarmUpController()
        val current = Storyboard.Index(0, 1)
        val target = Storyboard.Index(0, 2)
        controller.begin(units, current, target)

        assertFalse(controller.isAwayFromStart(current, target), "the scrubbed start itself")
        assertTrue(controller.isCovering, "the run keeps going")
        assertTrue(controller.isAwayFromStart(target, target), "settling counts as moving away")
        assertTrue(controller.isAwayFromStart(current, Storyboard.Index(0, 3)), "a new target counts")
        assertTrue(controller.isAwayFromStart(Storyboard.Index(1, 0), Storyboard.Index(1, 0)))
    }

    @Test
    fun `present now from a scrubbed start reports the resting target, not the step before`() {
        val controller = PresentationWarmUpController()
        val calls = mutableListOf<Storyboard.Index?>()
        controller.onPresentNow = { calls += it }
        controller.begin(units, Storyboard.Index(0, 1), Storyboard.Index(0, 2))

        assertTrue(controller.presentNow())

        assertEquals(listOf<Storyboard.Index?>(Storyboard.Index(0, 2)), calls)
        assertEquals(Storyboard.Index(0, 1), controller.startIndex)
        assertEquals(Storyboard.Index(0, 2), controller.startTarget)
    }

    @Test
    fun `a resting start is away as soon as either index changes`() {
        val controller = PresentationWarmUpController()
        controller.begin(units, start)
        assertFalse(controller.isAwayFromStart(start, start))
        assertTrue(controller.isAwayFromStart(start, Storyboard.Index(0, 2)))
        assertEquals(start, controller.startTarget)
    }

    @Test
    fun `nothing is away from the start while idle`() {
        val controller = PresentationWarmUpController()
        assertFalse(controller.isAwayFromStart(start, Storyboard.Index(3, 0)))
    }

    @Test
    fun `present now does nothing when no run covers the stage`() {
        val controller = PresentationWarmUpController()
        var called = false
        controller.onPresentNow = { called = true }
        assertFalse(controller.presentNow())
        assertFalse(called)
        assertEquals(WarmUpPhase.Idle, controller.phase)
    }

    @Test
    fun `units finished after present now do not move progress`() {
        val controller = PresentationWarmUpController()
        controller.begin(units, start)
        controller.presentNow()
        controller.completeUnit(units[0], 1L)
        assertEquals(0, controller.progress?.completedUnits)
        assertEquals(WarmUpPhase.Stopped, controller.phase)
    }

    @Test
    fun `reset clears every trace of the run`() {
        val controller = PresentationWarmUpController()
        controller.begin(units, start)
        controller.completeUnit(units[0], 1L)
        controller.reset()

        assertEquals(WarmUpPhase.Idle, controller.phase)
        assertTrue(controller.plan.isEmpty())
        assertNull(controller.startIndex)
        assertNull(controller.startTarget)
        assertNull(controller.progress)
        assertEquals(0, controller.nextUnit)
        assertTrue(controller.warmedSegments.isEmpty())
    }

    @Test
    fun `awaitRunning reports whether the run may go on`() = runBlocking {
        val controller = PresentationWarmUpController()
        controller.begin(units, start)
        assertTrue(controller.awaitRunning())
        controller.presentNow()
        assertFalse(controller.awaitRunning())
    }
}
