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
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.Phases
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Timing
import dev.sebastiano.ciacola.studio.TimelineAnimaticSyncEffects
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

    private fun twoSlideDeck(firstStepDelayMs: Int): DeckDocument {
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
        return loadFoundationTestDocument().copy(slides = listOf(slide("s1", firstStepDelayMs), slide("s2", 0)))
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
