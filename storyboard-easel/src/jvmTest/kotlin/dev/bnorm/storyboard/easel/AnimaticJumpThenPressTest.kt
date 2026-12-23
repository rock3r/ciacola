package dev.bnorm.storyboard.easel

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.text.Text
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * A press right after a jump steps from the slide that was jumped to, also while the jump still
 * lands. It must not undo the jump.
 */
@OptIn(ExperimentalTestApi::class)
class AnimaticJumpThenPressTest {
    private val deck = Storyboard.build(title = "JumpThenPress") {
        repeat(3) { scene(frames = listOf(0, 1, 2)) { Text("scene") } }
    }

    @Test
    fun aForwardPressAfterAJumpBackStepsFromTheNewSlide() = assertLands(
        start = Storyboard.Index(2, 2),
        jump = Storyboard.Index(0, 1),
        press = AdvanceDirection.Forward,
        expected = Storyboard.Index(0, 2),
    )

    @Test
    fun aBackwardPressAfterAJumpAheadStepsFromTheNewSlide() = assertLands(
        start = Storyboard.Index(0, 0),
        jump = Storyboard.Index(2, 1),
        press = AdvanceDirection.Backward,
        expected = Storyboard.Index(2, 0),
    )

    /** Tries the press in the jump's own frame (gap 0) and one to six frames later. */
    private fun assertLands(start: Storyboard.Index, jump: Storyboard.Index, press: AdvanceDirection, expected: Storyboard.Index) {
        val failures = (0..6).mapNotNull { gap ->
            val landed = landing(start, jump, press, gap)
            if (landed == expected) null else "gap $gap frames: landed on $landed"
        }
        assertTrue(failures.isEmpty(), "Expected $expected:\n" + failures.joinToString("\n"))
    }

    private fun landing(start: Storyboard.Index, jump: Storyboard.Index, press: AdvanceDirection, gap: Int): Storyboard.Index {
        var landed: Storyboard.Index? = null
        runComposeUiTest {
            mainClock.autoAdvance = false
            lateinit var animatic: Animatic
            lateinit var scope: CoroutineScope
            setContent {
                scope = rememberCoroutineScope()
                Box(Modifier.size(200.dp, 120.dp)) {
                    animatic = rememberAnimatic(initialIndex = start, storyboard = { deck })
                    Easel(animatic)
                }
            }
            mainClock.advanceTimeBy(200)
            assertEquals(start, runOnIdle { animatic.currentIndex })

            val jobs = mutableListOf<Job>()
            runOnIdle { jobs += scope.launch { animatic.jumpTo(jump) } }
            repeat(gap) { mainClock.advanceTimeByFrame() }
            runOnIdle { jobs += scope.launch { animatic.advance(press) } }

            var frames = 0
            while (jobs.any { !it.isCompleted } && frames++ < 600) mainClock.advanceTimeByFrame()
            assertTrue(jobs.all { it.isCompleted }, "Navigation finished")
            landed = runOnIdle { animatic.currentIndex }
        }
        return landed!!
    }
}
