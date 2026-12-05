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
}
