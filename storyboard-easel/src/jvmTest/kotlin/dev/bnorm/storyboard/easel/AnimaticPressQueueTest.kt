package dev.bnorm.storyboard.easel

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import dev.bnorm.storyboard.text.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Frame
import dev.bnorm.storyboard.Storyboard
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Presses that arrive while a long segment plays (for example a 5 s specimen track played
 * backward) must each step one beat. The Story and Presenter windows launch each press in its own
 * coroutine; [Animatic.advance] supersedes the running press itself.
 */
@OptIn(ExperimentalTestApi::class)
class AnimaticPressQueueTest {

    private val deck = Storyboard.build(title = "PressQueue") {
        repeat(3) {
            scene(frames = listOf(0, 1, 2)) {
                val x by transition.animateFloat(
                    transitionSpec = { tween(durationMillis = 5_000, easing = LinearEasing) },
                    label = "x",
                ) { frame ->
                    when (frame) {
                        is Frame.Value -> frame.value.toFloat()
                        else -> 0f
                    }
                }
                Text("x=$x")
            }
        }
    }

    @Test
    fun everyBackwardPressDuringALongSegmentStepsOneBeat() {
        // Three backward presses from scene 2 beat 2 land on scene 1 beat 2, whatever the gap
        // between the last two (0 frames: both handled in the same frame).
        val failures = listOf(0, 1, 2, 3, 5, 8).mapNotNull { gap ->
            val landed = landingAfterPresses(
                start = Storyboard.Index(2, 2),
                presses = listOf(AdvanceDirection.Backward, AdvanceDirection.Backward, AdvanceDirection.Backward),
                lastGapFrames = gap,
            )
            if (landed == Storyboard.Index(1, 2)) null else "gap $gap frames: landed on $landed"
        }
        assertTrue(failures.isEmpty(), "Presses were lost:\n" + failures.joinToString("\n"))
    }

    @Test
    fun forwardPressesInOneFrameAreAllCounted() {
        val landed = landingAfterPresses(
            start = Storyboard.Index(0, 0),
            presses = List(4) { AdvanceDirection.Forward },
            lastGapFrames = 0,
            firstGapFrames = 0,
        )
        assertEquals(Storyboard.Index(1, 1), landed)
    }

    @Test
    fun reversingAfterABurstLandsOneBeatBack() {
        // Forward, forward, then backward in the same frame: two steps forward and one back.
        val landed = landingAfterPresses(
            start = Storyboard.Index(1, 0),
            presses = listOf(AdvanceDirection.Forward, AdvanceDirection.Forward, AdvanceDirection.Backward),
            lastGapFrames = 0,
        )
        assertEquals(Storyboard.Index(1, 1), landed)
    }

    private fun landingAfterPresses(
        start: Storyboard.Index,
        presses: List<AdvanceDirection>,
        lastGapFrames: Int,
        firstGapFrames: Int = 30,
    ): Storyboard.Index {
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

            val jobs = mutableListOf<Job>()
            presses.forEachIndexed { i, direction ->
                val gap = when (i) {
                    0 -> 0
                    presses.lastIndex -> lastGapFrames
                    else -> firstGapFrames
                }
                repeat(gap) { mainClock.advanceTimeByFrame() }
                runOnIdle { jobs += scope.launch { animatic.advance(direction) } }
            }

            var frames = 0
            while (jobs.any { !it.isCompleted } && frames++ < 3_000) mainClock.advanceTimeByFrame()
            assertTrue(jobs.all { it.isCompleted }, "Navigation finished")
            landed = runOnIdle { animatic.currentIndex }
        }
        return landed!!
    }
}
