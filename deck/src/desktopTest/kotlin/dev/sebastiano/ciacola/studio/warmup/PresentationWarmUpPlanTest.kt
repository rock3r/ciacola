package dev.sebastiano.ciacola.studio.warmup

import dev.bnorm.storyboard.easel.Animatic
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PresentationWarmUpPlanTest {
    /** Two slides: slide 0 with boundary start, two beats and boundary end; slide 1 likewise. */
    private val states = listOf(
        state(0, scene = 0, frame = -1, start = true),
        state(1, scene = 0, frame = 0),
        state(2, scene = 0, frame = 1),
        state(3, scene = 0, frame = 2, end = true),
        state(4, scene = 1, frame = -1, start = true),
        state(5, scene = 1, frame = 0),
        state(6, scene = 1, frame = 1, end = true),
    )

    @Test
    fun `plan has one unit per segment plus the final rest`() {
        val plan = PresentationWarmUpPlanner.plan(states)

        assertEquals(states.size, plan.size)
        assertEquals((0 until states.size).toList(), plan.map { it.segment })
        plan.dropLast(1).forEachIndexed { i, unit ->
            assertEquals(states[i].sceneIndex, unit.fromSceneIndex)
            assertEquals(states[i].frameIndex, unit.fromFrameIndex)
            assertEquals(states[i + 1].sceneIndex, unit.toSceneIndex)
            assertEquals(states[i + 1].frameIndex, unit.toFrameIndex)
            assertEquals(PresentationWarmUpPlanner.DefaultFractions, unit.fractions)
            assertFalse(unit.isFinalRest)
        }
        assertTrue(plan.last().isFinalRest)
        assertEquals(listOf(0f), plan.last().fractions)
    }

    @Test
    fun `plan covers every slide transition and every beat`() {
        val plan = PresentationWarmUpPlanner.plan(states)
        val crossings = plan.filter { it.fromSceneIndex != it.toSceneIndex }
        assertEquals(listOf(3), crossings.map { it.segment })
        val beats = plan.filter { !it.isFinalRest && it.fromSceneIndex == it.toSceneIndex }
        assertEquals(listOf(0, 1, 2, 4, 5), beats.map { it.segment })
    }

    @Test
    fun `plan of an empty deck is empty and a one-state deck rests once`() {
        assertTrue(PresentationWarmUpPlanner.plan(emptyList()).isEmpty())
        val single = PresentationWarmUpPlanner.plan(listOf(state(0, scene = 0, frame = 0)))
        assertEquals(1, single.size)
        assertTrue(single.single().isFinalRest)
    }

    @Test
    fun `plan sorts and deduplicates fractions and rejects bad ones`() {
        val plan = PresentationWarmUpPlanner.plan(states, fractions = listOf(0.5f, 0f, 0.5f))
        assertEquals(listOf(0f, 0.5f), plan.first().fractions)
        assertFailsWith<IllegalArgumentException> { PresentationWarmUpPlanner.plan(states, emptyList()) }
        assertFailsWith<IllegalArgumentException> { PresentationWarmUpPlanner.plan(states, listOf(1.5f)) }
    }

    @Test
    fun `plan starts at the current state and wraps around to the segments before it`() {
        val plan = PresentationWarmUpPlanner.plan(states, startState = 4)
        assertEquals(listOf(4, 5, 6, 0, 1, 2, 3), plan.map { it.segment })
        assertEquals(
            PresentationWarmUpPlanner.plan(states).map { it.segment },
            PresentationWarmUpPlanner.plan(states, startState = -3).map { it.segment },
        )
        assertEquals(listOf(6, 0, 1, 2, 3, 4, 5), PresentationWarmUpPlanner.plan(states, startState = 99).map { it.segment })
    }

    @Test
    fun `unit keys change only for units that touch a changed slide`() {
        val before = PresentationWarmUpPlanner.plan(states, sceneKey = { "slide-$it-v1" })
        val after = PresentationWarmUpPlanner.plan(
            states,
            sceneKey = { if (it == 1) "slide-1-v2" else "slide-$it-v1" },
        )
        val changed = before.zip(after).filter { (a, b) -> a.key != b.key }.map { it.first.segment }
        // Segment 3 crosses into slide 1, and 4..6 are inside slide 1.
        assertEquals(listOf(3, 4, 5, 6), changed)
        assertEquals(before.map { it.key }.toSet().size, before.size, "every unit has its own key")
    }

    @Test
    fun `progress counts units and estimates time from the recent mean`() {
        val progress = WarmUpProgress(totalUnits = 10, window = 2)
        assertEquals(0, progress.percent)
        assertNull(progress.etaMillis)

        progress.recordUnit(100_000_000L) // 100 ms
        assertEquals(10, progress.percent)
        assertEquals(900L, progress.etaMillis)

        progress.recordUnit(300_000_000L)
        progress.recordUnit(100_000_000L) // window keeps the last two: 300 and 100 ms
        assertEquals(200_000_000L, progress.meanUnitNanos)
        assertEquals(300_000_000L, progress.longestRecentUnitNanos)
        assertEquals(7 * 200L, progress.etaMillis)

        progress.recordUnit(100_000_000L) // the 300 ms unit leaves the window
        assertEquals(100_000_000L, progress.longestRecentUnitNanos)
    }

    @Test
    fun `progress never passes the total and an empty plan is done`() {
        val progress = WarmUpProgress(totalUnits = 2)
        repeat(5) { progress.recordUnit(1_000_000L) }
        assertEquals(2, progress.completedUnits)
        assertEquals(100, progress.percent)
        assertEquals(0L, progress.etaMillis)

        val empty = WarmUpProgress(totalUnits = 0)
        assertEquals(1f, empty.fraction)
        assertEquals(100, empty.percent)
    }

    @Test
    fun `rebase moves to a new plan and keeps the time estimate`() {
        val progress = WarmUpProgress(totalUnits = 10)
        repeat(4) { progress.recordUnit(100_000_000L) }

        progress.rebase(totalUnits = 8, completedUnits = 3)
        assertEquals(3, progress.completedUnits)
        assertEquals(37, progress.percent)
        assertEquals(5 * 100L, progress.etaMillis, "the recent unit times survive the rebase")

        progress.recordTime(300_000_000L)
        assertEquals(3, progress.completedUnits, "a time alone does not move the progress")
    }

    @Test
    fun `percent rounds down so 100 means every unit is done`() {
        val progress = WarmUpProgress(totalUnits = 3)
        progress.recordUnit(1L)
        progress.recordUnit(1L)
        assertEquals(66, progress.percent)
    }

    @Test
    fun `eta text is short and plain`() {
        assertEquals("Estimating time left", WarmUpProgress.formatEta(null))
        assertEquals("Less than a second left", WarmUpProgress.formatEta(400L))
        assertEquals("About 2 s left", WarmUpProgress.formatEta(1_200L))
        assertEquals("About 89 s left", WarmUpProgress.formatEta(89_000L))
        assertEquals("About 2 min left", WarmUpProgress.formatEta(120_000L))
    }

    private fun state(index: Int, scene: Int, frame: Int, start: Boolean = false, end: Boolean = false) =
        Animatic.StateDescriptor(index, scene, frame, isBoundaryStart = start, isBoundaryEnd = end)
}
