package dev.bnorm.storyboard.easel

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.Text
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
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Stepping backward rests directly on the previous beat ([BackwardNavigation.Instant]), the way
 * Keynote steps back, even when the segment in between lasts 5 s. Forward steps still animate, and
 * [BackwardNavigation.Animated] (used by the video export) still plays segments in reverse.
 */
@OptIn(ExperimentalTestApi::class)
class AnimaticInstantBackwardTest {

    private val deck = Storyboard.build(title = "InstantBackward") {
        repeat(3) {
            scene(frames = listOf(0, 1, 2)) {
                val x by transition.animateFloat(
                    transitionSpec = { tween(durationMillis = SEGMENT_MS, easing = LinearEasing) },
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
    fun backwardStepRestsOnThePreviousBeatWithoutAnimating() {
        val run = navigate(start = Storyboard.Index(1, 2), presses = listOf(AdvanceDirection.Backward))
        assertEquals(Storyboard.Index(1, 1), run.landed)
        assertInstant(run)
    }

    @Test
    fun backwardStepAcrossASlideBoundaryIsInstant() {
        val run = navigate(start = Storyboard.Index(1, 0), presses = listOf(AdvanceDirection.Backward))
        assertEquals(Storyboard.Index(0, 2), run.landed)
        assertInstant(run)
    }

    @Test
    fun backwardStepOnTheFirstBeatStaysThere() {
        val run = navigate(start = Storyboard.Index(0, 0), presses = listOf(AdvanceDirection.Backward))
        assertEquals(Storyboard.Index(0, 0), run.landed)
        assertInstant(run)
    }

    @Test
    fun burstOfBackwardPressesLandsExactly() {
        for (gap in listOf(0, 1, 2, 5)) {
            val run = navigate(
                start = Storyboard.Index(2, 2),
                presses = List(5) { AdvanceDirection.Backward },
                gapFrames = gap,
            )
            assertEquals(Storyboard.Index(1, 0), run.landed, "gap $gap frames")
            assertTrue(run.frames < 5 * MAX_INSTANT_FRAMES, "gap $gap: burst took ${run.frames} frames")
            assertTrue(run.restsOnLanding, "gap $gap: transition rests on the landed beat")
        }
    }

    @Test
    fun backwardDuringAForwardSegmentSnapsToTheBeatItStartedFrom() {
        // The forward segment is a third of the way through its 5 s when the backward press comes.
        val run = navigate(
            start = Storyboard.Index(1, 0),
            presses = listOf(AdvanceDirection.Forward, AdvanceDirection.Backward),
            gapFrames = 100,
        )
        assertEquals(Storyboard.Index(1, 0), run.landed)
        assertTrue(run.framesAfterLastPress <= MAX_INSTANT_FRAMES, "took ${run.framesAfterLastPress} frames")
        assertTrue(run.restsOnLanding)
        assertFalse(run.frozenAtEnd)
    }

    @Test
    fun backwardDuringAForwardSegmentAcrossASlideBoundary() {
        val run = navigate(
            start = Storyboard.Index(0, 2),
            presses = listOf(AdvanceDirection.Forward, AdvanceDirection.Backward),
            gapFrames = 40,
        )
        assertEquals(Storyboard.Index(0, 2), run.landed)
        assertTrue(run.framesAfterLastPress <= MAX_INSTANT_FRAMES, "took ${run.framesAfterLastPress} frames")
        assertTrue(run.restsOnLanding)
        assertFalse(run.frozenAtEnd)
    }

    @Test
    fun forwardAfterAnInstantBackwardStillAnimates() {
        val run = navigate(
            start = Storyboard.Index(1, 2),
            presses = listOf(AdvanceDirection.Backward, AdvanceDirection.Forward),
            gapFrames = 30,
        )
        assertEquals(Storyboard.Index(1, 2), run.landed)
        assertTrue(run.framesAfterLastPress >= MIN_ANIMATED_FRAMES, "took ${run.framesAfterLastPress} frames")
    }

    @Test
    fun forwardStepStillAnimates() {
        val run = navigate(start = Storyboard.Index(1, 1), presses = listOf(AdvanceDirection.Forward))
        assertEquals(Storyboard.Index(1, 2), run.landed)
        assertTrue(run.frames >= MIN_ANIMATED_FRAMES, "forward step took only ${run.frames} frames")
        assertTrue(run.sawMidSegment, "forward step shows in-between frames")
    }

    @Test
    fun animatedPolicyStillPlaysBackwardInReverse() {
        val run = navigate(
            start = Storyboard.Index(1, 2),
            presses = listOf(AdvanceDirection.Backward),
            policy = BackwardNavigation.Animated,
        )
        assertEquals(Storyboard.Index(1, 1), run.landed)
        assertTrue(run.frames >= MIN_ANIMATED_FRAMES, "reverse step took only ${run.frames} frames")
        assertTrue(run.sawMidSegment, "reverse step shows in-between frames")
    }

    private fun assertInstant(run: Run) {
        assertTrue(run.frames <= MAX_INSTANT_FRAMES, "backward step took ${run.frames} frames")
        assertFalse(run.sawMidSegment, "backward step presented an in-between frame")
        assertTrue(run.restsOnLanding, "transition rests on the landed beat")
        assertFalse(run.frozenAtEnd, "stage is live again")
    }

    private class Run(
        val landed: Storyboard.Index,
        val frames: Int,
        val framesAfterLastPress: Int,
        val sawMidSegment: Boolean,
        val restsOnLanding: Boolean,
        val frozenAtEnd: Boolean,
    )

    private fun navigate(
        start: Storyboard.Index,
        presses: List<AdvanceDirection>,
        gapFrames: Int = 0,
        policy: BackwardNavigation = BackwardNavigation.Instant,
    ): Run {
        lateinit var run: Run
        runComposeUiTest {
            mainClock.autoAdvance = false
            lateinit var animatic: Animatic
            lateinit var scope: CoroutineScope
            setContent {
                scope = rememberCoroutineScope()
                Box(Modifier.size(200.dp, 120.dp)) {
                    animatic = rememberAnimatic(initialIndex = start, backwardNavigation = policy) { deck }
                    Easel(animatic)
                }
            }
            mainClock.advanceTimeBy(200)

            var frames = 0
            var sawMidSegment = false
            fun frame() {
                mainClock.advanceTimeByFrame()
                frames++
                runOnIdle {
                    // A presented (unfrozen) frame part-way through a segment.
                    val fraction = animatic.activeFraction
                    if (!animatic.scrubSettling && fraction > 0f && fraction < 1f) sawMidSegment = true
                }
            }

            val jobs = mutableListOf<Job>()
            var lastPressFrame = 0
            presses.forEachIndexed { i, direction ->
                if (i > 0) repeat(gapFrames) { frame() }
                lastPressFrame = frames
                runOnIdle { jobs += scope.launch { animatic.advance(direction) } }
            }
            while (jobs.any { !it.isCompleted } && frames < 3_000) frame()
            assertTrue(jobs.all { it.isCompleted }, "Navigation finished")
            // Let the landed frame reach the screen.
            mainClock.advanceTimeByFrame()
            run = runOnIdle {
                val ts = animatic.transition
                Run(
                    landed = animatic.currentIndex,
                    frames = frames,
                    framesAfterLastPress = frames - lastPressFrame,
                    sawMidSegment = sawMidSegment,
                    restsOnLanding = animatic.targetIndex == animatic.currentIndex &&
                        ts.currentState == ts.targetState &&
                        ts.currentState.index == animatic.currentIndex,
                    frozenAtEnd = animatic.scrubSettling,
                )
            }
        }
        return run
    }

    private companion object {
        const val SEGMENT_MS = 5_000

        /** A backward step may spend a few frames composing the snap behind a frozen frame. */
        const val MAX_INSTANT_FRAMES = 12

        /** A 5 s segment at 16 ms per frame takes about 300 frames. */
        const val MIN_ANIMATED_FRAMES = 250
    }
}
