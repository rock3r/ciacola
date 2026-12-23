package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.AutoAdvanceController
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

/**
 * Replays observation sequences of a presenting animatic through [AutoAdvanceArrivalTracker]. The
 * first one was logged in the running app (#416): a forward step that has to wait for a live frame
 * before it starts is first seen with its target moved but its segment not yet set
 * (`fromIdx == toIdx`), which used to read as a jump and left the beat without its timer.
 */
class AutoAdvanceArrivalTrackerTest {
    /** Never runs anything, so a scheduled auto-advance stays pending for the test to see. */
    private object Never : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) = Unit
    }

    private val doc = DeckDocument(
        id = "tracker",
        slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec(autoAdvanceMs = 3_000), BeatSpec()))),
    )
    private val controller = AutoAdvanceController(scope = CoroutineScope(Job() + Never), onAdvanceForward = {})
    private val tracker = AutoAdvanceArrivalTracker(initialScrubEpoch = 0)

    private fun see(
        cur: Int,
        tgt: Int,
        from: Int,
        to: Int,
        settling: Boolean = false,
        fraction: Float = 0f,
    ) = tracker.observe(
        AutoAdvanceObservation(
            cur = Storyboard.Index(0, cur),
            tgt = Storyboard.Index(0, tgt),
            fromIdx = from,
            toIdx = to,
            settling = settling,
            scrubEpoch = 0,
            activeFraction = fraction,
            scrubbing = false,
        ),
        doc,
        controller,
    )

    @Test
    fun aForwardStepFirstSeenBeforeItsSegmentStartsStillArmsTheTimer() {
        see(cur = 0, tgt = 0, from = 0, to = 0)
        // As logged in the app: the target moved, the segment has not been set yet.
        see(cur = 0, tgt = 1, from = 0, to = 0)
        see(cur = 0, tgt = 1, from = 0, to = 1, settling = true)
        see(cur = 0, tgt = 1, from = 0, to = 1)
        see(cur = 0, tgt = 1, from = 0, to = 1, fraction = 0.4f)
        see(cur = 0, tgt = 1, from = 0, to = 1, fraction = 0.99f)
        see(cur = 1, tgt = 1, from = 1, to = 1)

        assertTrue(controller.hasPendingAdvance, "Beat 1, reached by one forward step, must schedule its 3000 ms")
    }

    @Test
    fun aJumpNeverArmsTheTimer() {
        see(cur = 0, tgt = 0, from = 0, to = 0)
        see(cur = 0, tgt = 1, from = 1, to = 1, settling = true)
        see(cur = 1, tgt = 1, from = 1, to = 1)

        assertFalse(controller.hasPendingAdvance, "jumpTo must never schedule an auto-advance")
    }

    @Test
    fun aJumpThatInterruptsAForwardStepNeverArmsTheTimer() {
        see(cur = 0, tgt = 0, from = 0, to = 0)
        see(cur = 0, tgt = 1, from = 0, to = 1, fraction = 0.3f)
        // A jump to the same beat lands while the forward step plays, frozen on the way.
        see(cur = 0, tgt = 1, from = 0, to = 1, settling = true, fraction = 0.3f)
        see(cur = 1, tgt = 1, from = 1, to = 1)

        assertFalse(controller.hasPendingAdvance, "A jump during a forward step must not schedule an auto-advance")
    }

    private val twoSlides = DeckDocument(
        id = "tracker-two-slides",
        slides = listOf(
            SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec(), BeatSpec())),
            SlideSpec(id = "s2", beats = listOf(BeatSpec(autoAdvanceMs = 300), BeatSpec())),
        ),
    )

    private fun seeOnTwoSlides(
        cur: Pair<Int, Int>,
        tgt: Pair<Int, Int>,
        from: Int,
        to: Int,
        settling: Boolean = false,
        fraction: Float = 0f,
    ) =
        tracker.observe(
            AutoAdvanceObservation(
                cur = Storyboard.Index(cur.first, cur.second),
                tgt = Storyboard.Index(tgt.first, tgt.second),
                fromIdx = from,
                toIdx = to,
                settling = settling,
                scrubEpoch = 0,
                activeFraction = fraction,
                scrubbing = false,
            ),
            twoSlides,
            controller,
        )

    @Test
    fun aForwardPressWhileThePreviousBeatStillAnimatesArmsTheTimer() {
        // As logged in the app (#534): the second press lands while slide 1's last build still plays,
        // so the animatic never rests on that beat. The step into slide 2 is first seen waiting for a
        // live frame, on the state the first step was heading to.
        seeOnTwoSlides(cur = 0 to 1, tgt = 0 to 1, from = 7, to = 7)
        seeOnTwoSlides(cur = 0 to 1, tgt = 0 to 2, from = 7, to = 7)
        seeOnTwoSlides(cur = 0 to 1, tgt = 0 to 2, from = 7, to = 8, settling = true)
        seeOnTwoSlides(cur = 0 to 1, tgt = 0 to 2, from = 7, to = 8)
        seeOnTwoSlides(cur = 0 to 2, tgt = 1 to 0, from = 8, to = 8)
        seeOnTwoSlides(cur = 0 to 2, tgt = 1 to 0, from = 8, to = 9, settling = true)
        seeOnTwoSlides(cur = 0 to 2, tgt = 1 to 0, from = 9, to = 10, settling = true)
        seeOnTwoSlides(cur = 0 to 2, tgt = 1 to 0, from = 10, to = 11, settling = true)
        seeOnTwoSlides(cur = 1 to 0, tgt = 1 to 0, from = 11, to = 11)

        assertTrue(controller.hasPendingAdvance, "Slide 2 beat 0, reached by forward presses only, must schedule its 300 ms")
    }

    @Test
    fun aTransitionFollowedByABuildInTheSameStepArmsTheTimer() {
        seeOnTwoSlides(cur = 0 to 2, tgt = 0 to 2, from = 8, to = 8)
        seeOnTwoSlides(cur = 0 to 2, tgt = 1 to 0, from = 8, to = 9, settling = true)
        // Slide 2's transition plays, then its first build plays from 0 again.
        for (fraction in listOf(0f, 0.5f, 0.98f)) seeOnTwoSlides(cur = 0 to 2, tgt = 1 to 0, from = 9, to = 10, fraction = fraction)
        seeOnTwoSlides(cur = 0 to 2, tgt = 1 to 0, from = 10, to = 11, settling = true)
        for (fraction in listOf(0f, 0.5f, 0.98f)) seeOnTwoSlides(cur = 0 to 2, tgt = 1 to 0, from = 10, to = 11, fraction = fraction)
        seeOnTwoSlides(cur = 1 to 0, tgt = 1 to 0, from = 11, to = 11)

        assertTrue(controller.hasPendingAdvance, "Slide 2 beat 0 must schedule its 300 ms after a transition and a build")
    }

    @Test
    fun aSecondPressHalfwayThroughABuildArmsTheNextBeatsTimer() {
        see(cur = 0, tgt = 0, from = 0, to = 0)
        see(cur = 0, tgt = 1, from = 0, to = 1, fraction = 0.6f)
        controller.cancelPending()
        // The second press snaps to beat 1 and plays the segment to beat 2 from 0.
        tracker.observe(observationOfTheThirdBeat(from = 1, to = 1), threeBeats, controller)
        tracker.observe(observationOfTheThirdBeat(from = 1, to = 2, settling = true), threeBeats, controller)
        tracker.observe(observationOfTheThirdBeat(from = 1, to = 2, fraction = 0.1f), threeBeats, controller)
        tracker.observe(observationOfTheThirdBeat(from = 2, to = 2, cur = 2), threeBeats, controller)

        assertTrue(controller.hasPendingAdvance, "Beat 2, reached by two forward presses, must schedule its 300 ms")
    }

    private val threeBeats = DeckDocument(
        id = "tracker-three-beats",
        slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec(), BeatSpec(autoAdvanceMs = 300)))),
    )

    private fun observationOfTheThirdBeat(from: Int, to: Int, cur: Int = 1, settling: Boolean = false, fraction: Float = 0f) =
        AutoAdvanceObservation(
            cur = Storyboard.Index(0, cur),
            tgt = Storyboard.Index(0, 2),
            fromIdx = from,
            toIdx = to,
            settling = settling,
            scrubEpoch = 0,
            activeFraction = fraction,
            scrubbing = false,
        )

    @Test
    fun aReversalWithinOneSegmentNeverArmsTheTimer() {
        see(cur = 0, tgt = 0, from = 0, to = 0)
        see(cur = 0, tgt = 1, from = 0, to = 1, fraction = 0.6f)
        see(cur = 0, tgt = 1, from = 0, to = 1, fraction = 0.3f)
        see(cur = 1, tgt = 1, from = 1, to = 1)

        assertFalse(controller.hasPendingAdvance, "Going back within a segment must not schedule an auto-advance")
    }

    @Test
    fun aTargetThatSkipsABeatNeverArmsTheTimer() {
        seeOnTwoSlides(cur = 0 to 0, tgt = 0 to 0, from = 0, to = 0)
        seeOnTwoSlides(cur = 0 to 0, tgt = 0 to 1, from = 0, to = 1)
        // The target moves past slide 1's last beat in one go: not a step the presenter took.
        seeOnTwoSlides(cur = 0 to 1, tgt = 1 to 0, from = 1, to = 2)
        seeOnTwoSlides(cur = 1 to 0, tgt = 1 to 0, from = 2, to = 2)

        assertFalse(controller.hasPendingAdvance, "Skipping a beat must not schedule an auto-advance")
    }
}
