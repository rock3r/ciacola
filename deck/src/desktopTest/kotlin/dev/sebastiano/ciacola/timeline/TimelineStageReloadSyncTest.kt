package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.buildFoundationTestStoryboard
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.Phases
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Timing
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.studio.TimelineAnimaticSyncEffects
import dev.sebastiano.ciacola.studio.remapSweepAfterRetime
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope

/**
 * The stage and the timeline playhead must agree after the document changes under a parked
 * playhead, for example when Studio reloads the deck after an external edit to its file.
 */
@OptIn(ExperimentalTestApi::class)
class TimelineStageReloadSyncTest {

    @Test
    fun stageFollowsPlayheadAfterExternalChangeRetimesTheParkedSegment() = runComposeUiTest {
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

        // An intra-slide build step transition ("1 -> 2" in the status bar), not a slide entrance.
        val before = controller.snapshot.snapshot
        val activeSlides = store.document.slides.filterNot { it.skipped }
        val span = before.stateSpans.first {
            !it.isHold && !it.isBoundary && it.durationMs > 200 && it.frameIndex >= 0 &&
                activeSlides[it.sceneIndex].beats.size > it.frameIndex + 1
        }
        val parkedMs = span.startMs + span.durationMs / 3
        runOnIdle { controller.seekToMs(parkedMs, isTimelineScrub = true) }
        mainClock.advanceTimeBy(400)
        waitForIdle()
        assertEquals(parkedMs, controller.playheadMs)
        assertStageMatchesPlayhead(controller, animatic, "before the external change")

        // Rewrite the step's timing the way an external edit to the .deck.json would, then reload.
        val slide = activeSlides[span.sceneIndex]
        val retimed = slide.copy(
            beats = slide.beats.mapIndexed { index, beat ->
                if (index == span.frameIndex + 1) {
                    beat.copy(
                        phases = Phases(
                            exit = Timing(delayMs = 900),
                            move = Timing(delayMs = 900),
                            enter = Timing(delayMs = 900),
                        ),
                    )
                } else {
                    beat
                }
            },
        )
        val newDocument = store.document.copy(
            slides = store.document.slides.map { if (it.id == slide.id) retimed else it },
        )
        runOnIdle {
            store.applyExternalChange(newDocument)
            controller.refreshSnapshot()
        }
        mainClock.advanceTimeBy(600)
        waitForIdle()

        val after = controller.snapshot.snapshot
        val newSpan = after.stateSpans.first { it.stateIndex == span.stateIndex && !it.isHold }
        assertNotEquals(span.durationMs, newSpan.durationMs, "The edit must retime the parked step")
        assertEquals(parkedMs, controller.playheadMs, "A reload keeps the playhead where the author parked it")
        assertStageMatchesPlayhead(controller, animatic, "after the external change")
    }

    @Test
    fun parkedPlayheadMovesWithItsStepWhenAnEarlierSlideIsRetimed() = runComposeUiTest {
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

        // Park inside a build step of a later slide, then retime the first slide's second step.
        val before = controller.snapshot.snapshot
        val activeSlides = store.document.slides.filterNot { it.skipped }
        val firstSlide = activeSlides.first()
        assertTrue(firstSlide.beats.size > 1, "The fixture's first slide needs a second build step")
        val span = before.stateSpans.first { !it.isHold && !it.isBoundary && it.durationMs > 200 && it.sceneIndex > 0 }
        val parkedMs = span.startMs + span.durationMs / 3
        runOnIdle { controller.seekToMs(parkedMs, allowCrossSlide = true, isTimelineScrub = true) }
        mainClock.advanceTimeBy(600)
        waitForIdle()
        assertStageMatchesPlayhead(controller, animatic, "before the external change")
        val stageStateBefore = animatic.activeFromStateIndex
        val stageFractionBefore = animatic.activeFraction

        val retimed = firstSlide.copy(
            beats = firstSlide.beats.mapIndexed { index, beat ->
                if (index == 1) beat.copy(phases = Phases(enter = Timing(delayMs = 900), move = Timing(delayMs = 900))) else beat
            },
        )
        runOnIdle {
            store.applyExternalChange(store.document.copy(slides = store.document.slides.map { if (it.id == firstSlide.id) retimed else it }))
            controller.refreshSnapshot()
        }
        mainClock.advanceTimeBy(600)
        waitForIdle()

        val newSpan = controller.snapshot.snapshot.stateSpans.first { it.stateIndex == span.stateIndex && !it.isHold }
        assertNotEquals(span.startMs, newSpan.startMs, "The edit must move the later step in time")
        assertEquals(newSpan.startMs + (parkedMs - span.startMs), controller.playheadMs, "The playhead moves with its step")
        assertEquals(stageStateBefore, animatic.activeFromStateIndex, "The stage stays in the same step")
        assertTrue(abs(stageFractionBefore - animatic.activeFraction) <= 0.01f, "The stage stays at the same moment of the step")
        assertStageMatchesPlayhead(controller, animatic, "after the external change")
    }

    @Test
    fun parkedPlayheadPastTheNewEndKeepsItsStepWhenAnEarlierSlideGetsShorter() = runComposeUiTest {
        val document = twoSlideDeck(firstStepDelayMs = 3000)
        val store = createLoadedTestDeckStore(document)
        val controller = DocumentTimelineController(store)
        val storyboard = buildFoundationTestStoryboard(document = document, store = store)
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

        // Park inside the last build step of the deck.
        val before = controller.snapshot.snapshot
        val span = before.stateSpans.first { !it.isHold && !it.isBoundary && it.sceneIndex == 1 && it.durationMs > 200 }
        val parkedMs = span.startMs + 200
        runOnIdle { controller.seekToMs(parkedMs, allowCrossSlide = true, isTimelineScrub = true) }
        mainClock.advanceTimeBy(600)
        waitForIdle()
        assertStageMatchesPlayhead(controller, animatic, "before the external change")
        val stageStateBefore = animatic.activeFromStateIndex

        // The first slide's step gets 3 s shorter, so the deck now ends before the parked time.
        runOnIdle {
            store.applyExternalChange(twoSlideDeck(firstStepDelayMs = 0))
            controller.refreshSnapshot()
        }
        mainClock.advanceTimeBy(600)
        waitForIdle()

        val after = controller.snapshot.snapshot
        assertTrue(parkedMs > after.totalDurationMs, "The edit must end the deck before the parked time")
        val newSpan = after.stateSpans.first { it.stateIndex == span.stateIndex && !it.isHold }
        assertEquals(newSpan.startMs + 200, controller.playheadMs, "The playhead keeps its step and offset")
        assertEquals(stageStateBefore, animatic.activeFromStateIndex, "The stage stays in the same step")
        assertStageMatchesPlayhead(controller, animatic, "after the external change")
    }

    @Test
    fun parkedPlayheadKeepsItsStepWhenAnEarlierSlideGetsLongerAndThenShorterAgain() = runComposeUiTest {
        val document = twoSlideDeck(firstStepDelayMs = 0)
        val store = createLoadedTestDeckStore(document)
        val controller = DocumentTimelineController(store)
        val storyboard = buildFoundationTestStoryboard(document = document, store = store)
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

        // Park inside the last build step of the deck.
        val span = controller.snapshot.snapshot.stateSpans
            .first { !it.isHold && !it.isBoundary && it.sceneIndex == 1 && it.durationMs > 200 }
        runOnIdle { controller.seekToMs(span.startMs + 200, allowCrossSlide = true, isTimelineScrub = true) }
        mainClock.advanceTimeBy(600)
        waitForIdle()
        assertStageMatchesPlayhead(controller, animatic, "before the external changes")
        val stageStateBefore = animatic.activeFromStateIndex

        // The first slide's step gets 6 s longer. The stage stays where it is, so no seek is needed.
        runOnIdle {
            store.applyExternalChange(twoSlideDeck(firstStepDelayMs = 6000))
            controller.refreshSnapshot()
        }
        mainClock.advanceTimeBy(600)
        waitForIdle()
        val longSpan = controller.snapshot.snapshot.stateSpans.first { it.stateIndex == span.stateIndex && !it.isHold }
        assertEquals(longSpan.startMs + 200, controller.playheadMs, "The playhead moves with its step")
        assertStageMatchesPlayhead(controller, animatic, "after the first slide gets longer")

        // The playhead does not move. The step gets short again, so the refresh clamps the playhead.
        runOnIdle {
            store.applyExternalChange(twoSlideDeck(firstStepDelayMs = 0))
            controller.refreshSnapshot()
        }
        mainClock.advanceTimeBy(600)
        waitForIdle()
        val after = controller.snapshot.snapshot
        assertTrue(longSpan.startMs + 200 > after.totalDurationMs, "The edit must end the deck before the playhead")
        val shortSpan = after.stateSpans.first { it.stateIndex == span.stateIndex && !it.isHold }
        assertEquals(shortSpan.startMs + 200, controller.playheadMs, "The playhead keeps its step and offset")
        assertEquals(stageStateBefore, animatic.activeFromStateIndex, "The stage stays in the same step")
        assertStageMatchesPlayhead(controller, animatic, "after the first slide gets shorter again")
    }

    @Test
    fun stageFollowsTheRemappedPlayheadWhenAGestureThatRetimedTheDeckCommits() = runComposeUiTest {
        val document = twoSlideDeck(firstStepDelayMs = 0)
        val store = createLoadedTestDeckStore(document)
        val controller = DocumentTimelineController(store)
        val storyboard = buildFoundationTestStoryboard(document = document, store = store)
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

        // Park inside the last build step of the deck.
        val span = controller.snapshot.snapshot.stateSpans
            .first { !it.isHold && !it.isBoundary && it.sceneIndex == 1 && it.durationMs > 200 }
        runOnIdle { controller.seekToMs(span.startMs + 200, allowCrossSlide = true, isTimelineScrub = true) }
        mainClock.advanceTimeBy(600)
        waitForIdle()
        assertStageMatchesPlayhead(controller, animatic, "before the gesture")

        // A drag makes the first slide's step 3 s longer while the gesture is still active.
        runOnIdle {
            assertTrue(controller.beginGesture("Drag build delay"))
            assertTrue(controller.updateBuildTiming("s1", "line", buildIndex = 0, delayMs = 3000, useActiveGesture = true))
        }
        mainClock.advanceTimeBy(600)
        waitForIdle()

        // Committing the gesture changes nothing else. The stage must still follow the playhead.
        runOnIdle { controller.commitActiveGesture() }
        mainClock.advanceTimeBy(600)
        waitForIdle()
        val newSpan = controller.snapshot.snapshot.stateSpans.first { it.stateIndex == span.stateIndex && !it.isHold }
        assertNotEquals(span.startMs, newSpan.startMs, "The drag must move the later step in time")
        assertEquals(newSpan.startMs + 200, controller.playheadMs, "The playhead moves with its step")
        assertStageMatchesPlayhead(controller, animatic, "after the gesture commits")
    }

    @Test
    fun stageLandsOnTheParkedStepWhenAShorterReloadArrivesDuringASeek() = runComposeUiTest {
        val document = twoSlideDeck(firstStepDelayMs = 6000)
        val store = createLoadedTestDeckStore(document)
        val controller = DocumentTimelineController(store)
        val storyboard = buildFoundationTestStoryboard(document = document, store = store)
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

        // Seek into the last build step of the deck, which crosses to the second slide.
        val span = controller.snapshot.snapshot.stateSpans
            .first { !it.isHold && !it.isBoundary && it.sceneIndex == 1 && it.durationMs > 200 }
        mainClock.autoAdvance = false
        runOnIdle { controller.seekToMs(span.startMs + 200, allowCrossSlide = true, isTimelineScrub = true) }
        mainClock.advanceTimeByFrame()
        assertTrue(controller.isTimelineSeekInFlight, "The seek must still be running when the reload lands")
        assertTrue(animatic.scrubSettling, "The seek must still be waiting for its frames")

        // While the seek is suspended, the first slide's step gets 6 s shorter. The deck now ends
        // before the seek's time, so the refresh clamps the playhead.
        runOnIdle {
            store.applyExternalChange(twoSlideDeck(firstStepDelayMs = 0))
            controller.refreshSnapshot()
        }
        mainClock.autoAdvance = true
        mainClock.advanceTimeBy(1200)
        waitForIdle()

        val after = controller.snapshot.snapshot
        assertTrue(span.startMs + 200 > after.totalDurationMs, "The reload must end the deck before the seek's time")
        val newSpan = after.stateSpans.first { it.stateIndex == span.stateIndex && !it.isHold }
        assertEquals(newSpan.startMs + 200, controller.playheadMs, "The playhead lands on the parked step and offset")
        assertEquals(span.stateIndex, animatic.activeFromStateIndex, "The stage lands on the parked step")
        assertStageMatchesPlayhead(controller, animatic, "after the seek and the reload")
    }

    @Test
    fun stageLandsOnTheParkedStepWhenAShorterReloadArrivesBeforeASeekStarts() = runComposeUiTest {
        val document = twoSlideDeck(firstStepDelayMs = 6000)
        val store = createLoadedTestDeckStore(document)
        val controller = DocumentTimelineController(store)
        val storyboard = buildFoundationTestStoryboard(document = document, store = store)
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

        // Request a seek into the last build step, and let a shorter reload land before the seek
        // starts. The reload ends the deck before the requested time.
        val span = controller.snapshot.snapshot.stateSpans
            .first { !it.isHold && !it.isBoundary && it.sceneIndex == 1 && it.durationMs > 200 }
        runOnIdle {
            controller.seekToMs(span.startMs + 200, allowCrossSlide = true, isTimelineScrub = true)
            store.applyExternalChange(twoSlideDeck(firstStepDelayMs = 0))
            controller.refreshSnapshot()
        }
        mainClock.advanceTimeBy(1200)
        waitForIdle()

        val after = controller.snapshot.snapshot
        assertTrue(span.startMs + 200 > after.totalDurationMs, "The reload must end the deck before the seek's time")
        val newSpan = after.stateSpans.first { it.stateIndex == span.stateIndex && !it.isHold }
        assertEquals(newSpan.startMs + 200, controller.playheadMs, "The playhead lands on the requested step and offset")
        assertEquals(span.stateIndex, animatic.activeFromStateIndex, "The stage lands on the requested step")
        assertStageMatchesPlayhead(controller, animatic, "after the reload and the seek")
    }

    @Test
    fun aDragThatMakesTheParkedSegmentLongerGivesTheStageItsNewLength() =
        assertRetimedStageMatchesFreshStage(delayBeforeMs = 0, edit = { dragLastStepTo(it, delayMs = 600) })

    @Test
    fun aDragThatMakesTheParkedSegmentShorterGivesTheStageItsNewLength() =
        assertRetimedStageMatchesFreshStage(delayBeforeMs = 600, edit = { dragLastStepTo(it, delayMs = 100) })

    @Test
    fun undoGivesTheParkedSegmentItsOldLengthBack() =
        assertRetimedStageMatchesFreshStage(
            delayBeforeMs = 0,
            firstEdit = { dragLastStepTo(it, delayMs = 600) },
            edit = { it.performUndo() },
        )

    /** Playback enters the step from the hold before it, so the playhead was never put inside the step. */
    @Test
    fun aDragAfterPlaybackEnteredTheSegmentAndPausedGivesTheStageItsNewLength() =
        assertRetimedStageMatchesFreshStage(
            delayBeforeMs = 600,
            arrive = { controller, _ ->
                val step = controller.lastStepSpan()
                seekTo(controller, step.startMs - 100)
                mainClock.autoAdvance = false
                runOnIdle { controller.togglePlayback() }
                advanceUntil("playback is inside the step") { controller.playheadMs > step.startMs + 100 }
                runOnIdle { controller.togglePlayback() }
                assertTrue(!controller.isPlaying, "Playback is paused")
            },
            edit = { dragLastStepTo(it, delayMs = 1200) },
        )

    /** Next plays the step without a seek from the timeline. An edit then stops the stage inside it. */
    @Test
    fun anEditWhileNextPlaysTheSegmentGivesTheStageItsNewLength() =
        assertRetimedStageMatchesFreshStage(
            delayBeforeMs = 1000,
            arrive = { controller, animatic ->
                val step = controller.lastStepSpan()
                seekTo(controller, step.startMs - 100)
                mainClock.autoAdvance = false
                runOnIdle { controller.stepBeat(1) }
                advanceUntil("Next is inside the step") {
                    animatic.activeFromStateIndex == step.stateIndex && animatic.stageTimeMs() > 100f && !animatic.scrubSettling
                }
            },
            edit = { assertTrue(it.updateBuildTiming("s2", "line", buildIndex = 0, delayMs = 2000)) },
        )

    /** The end of the step is a rest, so the way back starts the step again, with its new length. */
    @Test
    fun aDragWhileParkedAtTheEndOfTheSegmentGivesTheStageItsNewLength() =
        assertRetimedStageMatchesFreshStage(
            delayBeforeMs = 0,
            arrive = { controller, _ ->
                val step = controller.lastStepSpan()
                seekTo(controller, step.startMs + 200)
                runOnIdle { controller.isScrubbingRuler = true }
                seekTo(controller, step.startMs + step.durationMs)
                runOnIdle { controller.isScrubbingRuler = false }
            },
            edit = { dragLastStepTo(it, delayMs = 600) },
            afterEdits = { controller ->
                runOnIdle { controller.isScrubbingRuler = true }
                seekTo(controller, controller.lastStepSpan().startMs + 200)
            },
        )

    @Test
    fun anEditDuringPlaybackGivesTheRunningSegmentItsNewLength() = runComposeUiTest {
        val store = createLoadedTestDeckStore(twoSlideDeck(firstStepDelayMs = 0, secondStepDelayMs = 1000))
        val controller = DocumentTimelineController(store)
        val storyboard = buildFoundationTestStoryboard(document = store.document, store = store)
        lateinit var animatic: Animatic

        setContent {
            animatic = rememberAnimatic(storyboard = { storyboard })
            TimelineAnimaticSyncEffects(controller, animatic, appScope = rememberCoroutineScope())
            Box(Modifier.size(480.dp, 270.dp)) { Easel(animatic) }
        }
        waitForIdle()
        val span = controller.lastStepSpan()
        runOnIdle { controller.seekToMs(span.startMs + 200, allowCrossSlide = true, isTimelineScrub = true) }
        mainClock.advanceTimeBy(600)
        waitForIdle()

        mainClock.autoAdvance = false
        runOnIdle { controller.togglePlayback() }
        mainClock.advanceTimeBy(160)
        val lengthBefore = animatic.stageLengthMs()
        runOnIdle { assertTrue(controller.updateBuildTiming("s2", "line", buildIndex = 0, delayMs = 2000)) }
        mainClock.advanceTimeBy(640) // Enough frames for a rebuilt scene to settle, and still inside the step.

        assertTrue(controller.isPlaying, "The edit does not stop playback")
        assertEquals(span.stateIndex, animatic.activeFromStateIndex, "The same build step is still playing")
        assertEquals(1000f, animatic.stageLengthMs() - lengthBefore, 1f, "The running step is 1 s longer, as in the timeline")
        runOnIdle { controller.togglePlayback() }
    }

    @Test
    fun playbackGoesOnFromTheSameMomentWhenAnEarlierSlideGetsLonger() =
        assertPlaybackKeepsItsMoment(firstStepDelayBeforeMs = 0) { controller ->
            runOnIdle { assertTrue(controller.updateBuildTiming("s1", "line", buildIndex = 0, delayMs = 6000)) }
        }

    @Test
    fun playbackGoesOnFromTheSameMomentWhenAnEarlierSlideGetsShorter() =
        assertPlaybackKeepsItsMoment(firstStepDelayBeforeMs = 6000) { controller ->
            runOnIdle { assertTrue(controller.updateBuildTiming("s1", "line", buildIndex = 0, delayMs = 0)) }
        }

    @Test
    fun keepOnSlidePlaybackGoesOnFromTheSameMomentWhenAnEarlierSlideGetsLonger() =
        assertPlaybackKeepsItsMoment(firstStepDelayBeforeMs = 0, keepOnSlide = true) { controller ->
            runOnIdle { assertTrue(controller.updateBuildTiming("s1", "line", buildIndex = 0, delayMs = 6000)) }
        }

    @Test
    fun keepOnSlidePlaybackGoesOnFromTheSameMomentWhenAnEarlierSlideGetsShorter() =
        assertPlaybackKeepsItsMoment(firstStepDelayBeforeMs = 6000, keepOnSlide = true) { controller ->
            runOnIdle { assertTrue(controller.updateBuildTiming("s1", "line", buildIndex = 0, delayMs = 0)) }
        }

    @Test
    fun playbackGoesOnFromTheSameMomentWhenTheTimelineShowsAReloadSomeFramesLater() =
        assertPlaybackKeepsItsMoment(firstStepDelayBeforeMs = 0) { controller ->
            runOnIdle { controller.store.applyExternalChange(twoSlideDeck(firstStepDelayMs = 6000, secondStepDelayMs = 2000)) }
            // Studio plans a reload in the background, so playback still uses the old plan here.
            repeat(3) { mainClock.advanceTimeByFrame() }
            runOnIdle { controller.refreshSnapshot() }
        }

    @Test
    fun theSweepKeepsItsMomentInABuildAHoldAndATransition() {
        // Hold 0, build 0 -> 1, hold 1, transition 1 -> 2, hold 2.
        fun plan(holdMs: Int, buildMs: Int, transitionMs: Int): DeckTimelineSnapshot {
            var startMs = 0
            fun span(state: Int, scene: Int, frame: Int, durationMs: Int, isHold: Boolean, isBoundary: Boolean = false) =
                StateTimeSpan(state, scene, frame, startMs, durationMs, isBoundary, isHold).also { startMs += durationMs }
            val spans = listOfNotNull(
                span(0, 0, 0, holdMs, isHold = true),
                if (buildMs > 0) span(0, 0, 0, buildMs, isHold = false) else null,
                span(1, 0, 1, 1500, isHold = true),
                span(1, 0, 2, transitionMs, isHold = false, isBoundary = true),
                span(2, 1, 0, 1500, isHold = true),
            )
            return DeckTimelineSnapshot(startMs, slides = emptyList(), eventBeats = emptyList(), tracks = emptyList(), stateSpans = spans)
        }
        val before = plan(holdMs = 1000, buildMs = 400, transitionMs = 500)
        val later = plan(holdMs = 3000, buildMs = 400, transitionMs = 500)
        assertEquals(3100, remapSweepAfterRetime(before, later, 1100), "100 ms into the build")
        assertEquals(3500, remapSweepAfterRetime(before, later, 1500), "100 ms into the hold")
        assertEquals(5000, remapSweepAfterRetime(before, later, 3000), "100 ms into the transition")

        val shorterBuild = plan(holdMs = 1000, buildMs = 50, transitionMs = 500)
        assertEquals(1049, remapSweepAfterRetime(before, shorterBuild, 1100), "A shorter build is at its last moment")
        val noBuild = plan(holdMs = 1000, buildMs = 0, transitionMs = 500)
        assertEquals(1000, remapSweepAfterRetime(before, noBuild, 1300), "A build without time is over, and its hold starts")
    }

    @Test
    fun playheadFollowsAnEditWhilePlaybackWaitsOnAnEndlessLoop() = runComposeUiTest {
        val registry = deckSpecimens {
            specimen("demo.endlessLoop", label = "Endless Loop") {
                loop(name = "pulse", label = "Pulse", periodMs = 1_000L)
                content {}
            }
        }
        val deck = twoSlideDeck(firstStepDelayMs = 0)
        val loopNode = NodeSpec(
            id = "loop",
            frame = FrameSpec(100.0, 100.0, 400.0, 300.0),
            specimen = SpecimenPayload(ref = "demo.endlessLoop"),
        )
        val store = createLoadedTestDeckStore(
            deck.copy(slides = listOf(deck.slides[0], SlideSpec(id = "s2", beats = listOf(BeatSpec()), nodes = listOf(loopNode)))),
        )
        val controller = DocumentTimelineController(store = store, specimens = registry)
        val storyboard = buildFoundationTestStoryboard(document = store.document, store = store, specimens = registry)
        lateinit var animatic: Animatic

        setContent {
            animatic = rememberAnimatic(storyboard = { storyboard })
            TimelineAnimaticSyncEffects(controller, animatic, appScope = rememberCoroutineScope())
            Box(Modifier.size(480.dp, 270.dp)) { Easel(animatic) }
        }
        waitForIdle()
        seekTo(controller, controller.snapshot.snapshot.totalDurationMs - 200)
        runOnIdle { controller.playCurrentSlideOnly = true }
        mainClock.autoAdvance = false
        runOnIdle { controller.togglePlayback() }
        advanceUntil("playback waits on the loop") { controller.previewLoopsLive }
        mainClock.advanceTimeBy(160)
        val playheadBefore = controller.playheadMs
        val stageBefore = animatic.activeFromStateIndex

        runOnIdle { assertTrue(controller.updateBuildTiming("s1", "line", buildIndex = 0, delayMs = 1000)) }
        mainClock.advanceTimeBy(320)

        assertEquals(playheadBefore + 1000, controller.playheadMs, "The playhead moves with its step")
        assertEquals(stageBefore, animatic.activeFromStateIndex, "The stage stays on its step")
        assertTrue(controller.isPlaying, "The edit does not stop playback")
        assertTrue(controller.previewLoopsLive, "The loop still plays")
        runOnIdle { controller.togglePlayback() }
    }

    /**
     * Plays inside the last step, which lasts 2.4 s, and changes the length of the first slide with [edit].
     * Playback must go on from the same moment of the same step.
     */
    private fun assertPlaybackKeepsItsMoment(
        firstStepDelayBeforeMs: Int,
        keepOnSlide: Boolean = false,
        edit: ComposeUiTest.(DocumentTimelineController) -> Unit,
    ) = runComposeUiTest {
        val store = createLoadedTestDeckStore(twoSlideDeck(firstStepDelayBeforeMs, secondStepDelayMs = 2000))
        val controller = DocumentTimelineController(store)
        val storyboard = buildFoundationTestStoryboard(document = store.document, store = store)
        lateinit var animatic: Animatic

        setContent {
            animatic = rememberAnimatic(storyboard = { storyboard })
            TimelineAnimaticSyncEffects(controller, animatic, appScope = rememberCoroutineScope())
            Box(Modifier.size(480.dp, 270.dp)) { Easel(animatic) }
        }
        waitForIdle()
        val span = controller.lastStepSpan()
        seekTo(controller, span.startMs + 200)
        runOnIdle { controller.playCurrentSlideOnly = keepOnSlide }

        mainClock.autoAdvance = false
        runOnIdle { controller.togglePlayback() }
        mainClock.advanceTimeBy(160)
        val offsetBefore = controller.playheadMs - span.startMs
        val clockBefore = mainClock.currentTime
        edit(controller)
        mainClock.advanceTimeBy(320)

        val newSpan = controller.lastStepSpan()
        val expectedOffset = offsetBefore + (mainClock.currentTime - clockBefore).toInt()
        assertNotEquals(span.startMs, newSpan.startMs, "The edit must move the step in time")
        assertTrue(controller.isPlaying, "The edit does not stop playback")
        assertEquals(expectedOffset.toFloat(), (controller.playheadMs - newSpan.startMs).toFloat(), 34f, "Playback goes on from the same moment of the step")
        assertEquals("s2", controller.currentPresentedSlideId, "The timeline shows the same slide")
        assertEquals(span.stateIndex, animatic.activeFromStateIndex, "The stage plays the same step")
        assertEquals(expectedOffset.toFloat(), animatic.stageTimeMs(), 100f, "The stage shows the moment of the playhead")
        runOnIdle { controller.togglePlayback() }
    }

    private fun dragLastStepTo(controller: DocumentTimelineController, delayMs: Int) {
        assertTrue(controller.beginGesture("Drag build delay"))
        assertTrue(controller.updateBuildTiming("s2", "line", buildIndex = 0, delayMs = delayMs, useActiveGesture = true))
        controller.commitActiveGesture()
    }

    private fun ComposeUiTest.settle() {
        mainClock.autoAdvance = true
        mainClock.advanceTimeBy(600)
        waitForIdle()
    }

    private fun ComposeUiTest.seekTo(controller: DocumentTimelineController, timeMs: Int) {
        runOnIdle { controller.seekToMs(timeMs, allowCrossSlide = true, isTimelineScrub = true) }
        settle()
    }

    private fun ComposeUiTest.advanceUntil(what: String, condition: () -> Boolean) {
        repeat(120) {
            if (condition()) return
            mainClock.advanceTimeByFrame()
        }
        assertTrue(condition(), "Expected within 120 frames: $what")
    }

    /**
     * Stops the stage inside the last build step with [arrive], changes the step's timing with [edit],
     * and compares the stage with a second one that is built from the edited document and parked at
     * the same time. The two must agree in milliseconds, not only in their fraction of the step.
     */
    private fun assertRetimedStageMatchesFreshStage(
        delayBeforeMs: Int,
        arrive: ComposeUiTest.(DocumentTimelineController, Animatic) -> Unit = { controller, _ ->
            seekTo(controller, controller.lastStepSpan().startMs + 200)
        },
        firstEdit: ((DocumentTimelineController) -> Unit)? = null,
        afterEdits: ComposeUiTest.(DocumentTimelineController) -> Unit = {},
        edit: (DocumentTimelineController) -> Unit,
    ) = runComposeUiTest {
        val edited = DocumentTimelineController(createLoadedTestDeckStore(twoSlideDeck(firstStepDelayMs = 0, secondStepDelayMs = delayBeforeMs)))
        var fresh by mutableStateOf<DocumentTimelineController?>(null)
        val animatics = HashMap<DocumentTimelineController, Animatic>()

        setContent {
            Row {
                for (controller in listOfNotNull(edited, fresh)) {
                    val storyboard = remember(controller) {
                        buildFoundationTestStoryboard(document = controller.store.document, store = controller.store)
                    }
                    val animatic = rememberAnimatic(storyboard = { storyboard })
                    animatics[controller] = animatic
                    TimelineAnimaticSyncEffects(controller, animatic, appScope = rememberCoroutineScope())
                    Box(Modifier.size(480.dp, 270.dp)) { Easel(animatic) }
                }
            }
        }
        waitForIdle()
        val editedStage = animatics.getValue(edited)
        arrive(edited, editedStage)
        for (change in listOfNotNull(firstEdit, edit)) {
            val lengthBefore = edited.lastStepSpan().durationMs
            runOnIdle { change(edited) }
            settle()
            assertNotEquals(lengthBefore, edited.lastStepSpan().durationMs, "The edit must change the length of the step")
        }
        afterEdits(edited)

        val freshController = DocumentTimelineController(createLoadedTestDeckStore(edited.store.document))
        runOnIdle { fresh = freshController }
        settle()
        seekTo(freshController, edited.playheadMs)

        val freshStage = animatics.getValue(freshController)
        assertEquals(edited.lastStepSpan().stateIndex, editedStage.activeFromStateIndex, "The stage is still in the step")
        assertTrue(editedStage.stageTimeMs() > 0f, "The stage is inside the step, not at rest")
        assertEquals(freshStage.activeFromStateIndex, editedStage.activeFromStateIndex, "Both stages show the same step")
        assertEquals(freshStage.stageLengthMs(), editedStage.stageLengthMs(), 1f, "The step lasts as long as on a fresh stage")
        assertEquals(freshStage.stageTimeMs(), editedStage.stageTimeMs(), 1f, "The stage shows the same moment as a fresh one")
    }

    private fun DocumentTimelineController.lastStepSpan(): StateTimeSpan =
        snapshot.snapshot.stateSpans.first { !it.isHold && !it.isBoundary && it.sceneIndex == 1 && it.durationMs > 200 }

    private fun Animatic.stageLengthMs(): Float = effectiveDurationNanos() / 1_000_000f

    private fun Animatic.stageTimeMs(): Float = activeFraction * stageLengthMs()

    private fun twoSlideDeck(firstStepDelayMs: Int, secondStepDelayMs: Int = 0): DeckDocument {
        fun slide(id: String, delayMs: Int) = SlideSpec(
            id = id,
            beats = listOf(BeatSpec(), BeatSpec()),
            nodes = listOf(
                NodeSpec(
                    id = "line",
                    frame = FrameSpec(x = 100.0, y = 300.0, w = 1400.0, h = 100.0),
                    text = TextPayload(RichTextValue.Plain("A line for $id")),
                    builds = listOf(Build.Enter(beat = 1, effect = "fade", delayMs = delayMs, durationMs = 400)),
                ),
            ),
        )
        return loadFoundationTestDocument().copy(slides = listOf(slide("s1", firstStepDelayMs), slide("s2", secondStepDelayMs)))
    }

    private fun assertStageMatchesPlayhead(controller: DocumentTimelineController, animatic: Animatic, phase: String) {
        val snap = controller.snapshot.snapshot
        val (expectedState, expectedFraction) = snap.stateFractionForTimeMs(controller.playheadMs)
        assertEquals(expectedState, animatic.activeFromStateIndex, "Stage segment $phase")
        assertTrue(
            abs(expectedFraction - animatic.activeFraction) <= 0.01f,
            "Stage fraction $phase: expected $expectedFraction for playhead ${controller.playheadMs} ms, " +
                "but the stage is at ${animatic.activeFraction}",
        )
    }
}
