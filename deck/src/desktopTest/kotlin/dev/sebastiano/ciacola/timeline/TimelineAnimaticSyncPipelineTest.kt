package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.buildFoundationTestStoryboard
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.studio.TimelineAnimaticSyncEffects
import dev.sebastiano.ciacola.studio.shouldSkipWorkspacePresentedLocationSync
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope

@OptIn(ExperimentalTestApi::class)
class TimelineAnimaticSyncPipelineTest {

    @Test
    fun dragEndAfterIntraSlideBeatCrossingTriggersSingleCleanSettleRebuild() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        val controller = DocumentTimelineController(store)
        val storyboard = buildFoundationTestStoryboard(store = store)
        lateinit var animatic: Animatic
        lateinit var scope: CoroutineScope

        setContent {
            scope = rememberCoroutineScope()
            animatic = rememberAnimatic(storyboard = { storyboard })
            TimelineAnimaticSyncEffects(
                timelineController = controller,
                animatic = animatic,
                appScope = scope,
            )
            Box(Modifier.size(480.dp, 270.dp)) {
                Easel(animatic)
            }
        }
        waitForIdle()

        val snap = controller.snapshot.snapshot
        val slide0Spans = snap.stateSpans.filter { it.sceneIndex == 0 && !it.isHold && !it.isBoundary && it.durationMs > 80 }
        assertTrue(slide0Spans.size >= 2, "Foundation slide 0 must have >= 2 intra-slide animated spans")
        val firstSeg = slide0Spans[0]
        val secondSeg = slide0Spans[1]

        // Enter first segment initially (non-drag seek so we start cleanly settled inside firstSeg).
        runOnIdle { controller.seekToMs(firstSeg.startMs + 20, isTimelineScrub = true) }
        waitForIdle()
        mainClock.advanceTimeBy(300)
        waitForIdle()
        assertFalse(controller.isTimelineSeekInFlight)
        val epochAfterInitialEnter = animatic.scrubEpoch

        // Subcase A: dragging strictly within the same active segment must NOT trigger a drag-end rebuild.
        runOnIdle { controller.isScrubbingRuler = true }
        waitForIdle()
        runOnIdle { controller.seekToMs(firstSeg.startMs + firstSeg.durationMs / 2, isTimelineScrub = true) }
        waitForIdle()
        runOnIdle { controller.seekToMs(firstSeg.startMs + (firstSeg.durationMs * 0.75f).toInt(), isTimelineScrub = true) }
        waitForIdle()
        runOnIdle { controller.isScrubbingRuler = false }
        mainClock.advanceTimeBy(350)
        waitForIdle()
        assertEquals(epochAfterInitialEnter, animatic.scrubEpoch, "In-segment scrub must not force settle rebuild")
        assertFalse(controller.isTimelineSeekInFlight)

        // Subcase B: dragging across intra-slide beats runs in-place while held, then triggers ONE
        // clean settle rebuild on release even if (scrubbing, applying, hasPending) settles fast.
        runOnIdle { controller.isScrubbingRuler = true }
        waitForIdle()
        runOnIdle { controller.seekToMs(firstSeg.startMs + firstSeg.durationMs / 2, isTimelineScrub = true) }
        waitForIdle()
        runOnIdle { controller.seekToMs(secondSeg.startMs + secondSeg.durationMs / 2, isTimelineScrub = true) }
        waitForIdle()
        val epochMidDrag = animatic.scrubEpoch
        assertEquals(epochAfterInitialEnter, epochMidDrag, "Intra-slide beat crossing during drag must stay in-place")
        assertTrue(controller.isTimelineSeekInFlight, "Seek-in-flight stays true until drag-end settle rebuild completes")

        runOnIdle { controller.isScrubbingRuler = false }
        mainClock.advanceTimeBy(450)
        waitForIdle()
        assertEquals(epochMidDrag + 1, animatic.scrubEpoch, "Drag release after intra-slide crossing must trigger one clean settle rebuild")
        assertFalse(controller.isTimelineSeekInFlight, "isTimelineSeekInFlight must clear cleanly after settle rebuild")
    }

    @Test
    fun holdSpanZeroDurationPrevBeatAndFrameEndSyncBehaveCleanly() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        val controller = DocumentTimelineController(store)
        val storyboard = buildFoundationTestStoryboard(store = store)
        lateinit var animatic: Animatic
        lateinit var scope: CoroutineScope

        setContent {
            scope = rememberCoroutineScope()
            animatic = rememberAnimatic(storyboard = { storyboard })
            TimelineAnimaticSyncEffects(
                timelineController = controller,
                animatic = animatic,
                appScope = scope,
            )
            Box(Modifier.size(480.dp, 270.dp)) {
                Easel(animatic)
            }
        }
        waitForIdle()

        val snap = controller.snapshot.snapshot
        val firstHold = snap.stateSpans.first { it.isHold && it.durationMs >= 200 }
        val midHoldMs = firstHold.startMs + firstHold.durationMs / 2

        // 1. Hold-span scrub must preserve exact playheadMs inside the hold span after settle.
        runOnIdle { controller.seekToMs(midHoldMs, isTimelineScrub = true) }
        mainClock.advanceTimeBy(350)
        waitForIdle()
        assertEquals(midHoldMs, controller.playheadMs, "Stage settle must not snap playheadMs back to hold.startMs")

        // 2. Scrub mid-segment, then trigger Prev beat: playhead must land on beat-0 start line (0ms),
        // NOT get ignored by the zero-effective-duration resting guard.
        val firstAnim = snap.stateSpans.first { it.sceneIndex == 0 && !it.isHold && !it.isBoundary && it.durationMs > 80 }
        runOnIdle { controller.seekToMs(firstAnim.startMs + firstAnim.durationMs / 2, isTimelineScrub = true) }
        mainClock.advanceTimeBy(350)
        waitForIdle()
        runOnIdle { controller.stepBeat(-1) }
        mainClock.advanceTimeBy(1_200)
        waitForIdle()
        assertEquals(firstHold.startMs, controller.playheadMs, "Prev beat from mid-segment must sync playhead back to beat 0 line")
        assertEquals(0, controller.currentPresentedSceneIndex)
        assertEquals(0, controller.currentPresentedBeatIndex)

        // 3. Scrub onto Frame.End span and settle without jumping backward or forward.
        val endSpan = snap.stateSpans.first { it.isBoundary && it.frameIndex >= 0 && it.durationMs > 40 }
        val targetEndMs = endSpan.startMs + endSpan.durationMs / 2
        runOnIdle { controller.seekToMs(targetEndMs, isTimelineScrub = true) }
        mainClock.advanceTimeBy(400)
        waitForIdle()
        assertTrue(
            controller.playheadMs in endSpan.startMs..(endSpan.startMs + endSpan.durationMs),
            "Frame.End scrub must stay inside Frame.End span $endSpan, got ${controller.playheadMs}",
        )
    }

    @Test
    fun workspaceSyncGuardUpdatesStaleSlideIdAfterSlideReorderAtRest() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        val controller = DocumentTimelineController(store)
        val storyboard = buildFoundationTestStoryboard(store = store)
        lateinit var animatic: Animatic

        setContent {
            animatic = rememberAnimatic(storyboard = { storyboard })
            Box(Modifier.size(480.dp, 270.dp)) {
                Easel(animatic)
            }
        }
        waitForIdle()

        val activeSlides = store.document.slides.filterNot { it.skipped }
        val firstSlideId = activeSlides[0].id
        val reorderedSecondId = activeSlides[1].id
        controller.updatePresentedLocation(firstSlideId, sceneIndex = 0, beatIndex = 0)
        controller.seekToMs(0, allowCrossSlide = true)

        // Matching slideId skips redundant sync at rest.
        assertTrue(shouldSkipWorkspacePresentedLocationSync(controller, animatic, activeSlideId = firstSlideId))

        // If slide reordering changes which slide sits at sceneIndex 0 while stateIdx == 0 matches,
        // shouldSkipWorkspacePresentedLocationSync MUST return false so slideId refreshes immediately.
        assertFalse(shouldSkipWorkspacePresentedLocationSync(controller, animatic, activeSlideId = reorderedSecondId))
    }

    @Test
    fun stepBeatBeforeQueuedScrubConsumedClearsPendingAndInFlightFlags() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        val controller = DocumentTimelineController(store)
        val storyboard = buildFoundationTestStoryboard(store = store)
        lateinit var animatic: Animatic
        lateinit var scope: CoroutineScope

        setContent {
            scope = rememberCoroutineScope()
            animatic = rememberAnimatic(storyboard = { storyboard })
            TimelineAnimaticSyncEffects(
                timelineController = controller,
                animatic = animatic,
                appScope = scope,
            )
            Box(Modifier.size(480.dp, 270.dp)) {
                Easel(animatic)
            }
        }
        waitForIdle()

        val snap = controller.snapshot.snapshot
        val slide0Beat1 = snap.eventBeats.first { it.sceneIndex == 0 && it.frameIndex == 1 }
        val slide1Start = snap.slides[1].startMs

        // Queue a seek and immediately trigger stepBeat in the same UI turn before the scrub collector consumes it.
        runOnIdle {
            controller.seekToMs(slide1Start + 50, allowCrossSlide = true)
            controller.stepBeat(1)
            assertFalse(controller.isTimelineSeekInFlight, "stepBeat discarding unconsumed scrub must clear isTimelineSeekInFlight")
        }
        mainClock.advanceTimeBy(1_200)
        waitForIdle()

        assertFalse(controller.isTimelineSeekInFlight, "isTimelineSeekInFlight must stay cleared after beat step settles")
        assertEquals(0, controller.currentPresentedSceneIndex, "Discarded cross-slide seek must not stick; beat step stays on scene 0")
        assertEquals(1, controller.currentPresentedBeatIndex, "Stage beat advance to beat 1 must sync back to timeline")
        assertEquals(slide0Beat1.timeMs, controller.playheadMs, "Playhead must reflect synced beat 1 position")
    }
}
