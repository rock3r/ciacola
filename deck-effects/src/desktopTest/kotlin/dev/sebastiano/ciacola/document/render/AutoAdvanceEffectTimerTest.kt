package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertTrue
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * A beat's `autoAdvanceMs` timer, once scheduled, runs out unless the presenter actually navigates
 * or scrubs (#416). The timers here are real milliseconds, so the tests pump frames while waiting.
 */
class AutoAdvanceEffectTimerTest {
    private fun deck(vararg autoAdvanceMs: Int?): DeckDocument = DeckDocument(
        id = "auto-advance-timer",
        stage = compactStage(200, 120),
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = autoAdvanceMs.map { BeatSpec(autoAdvanceMs = it) },
                nodes = listOf(
                    NodeSpec(
                        id = "dot",
                        frame = FrameSpec(x = 20.0, y = 20.0, w = 40.0, h = 40.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#22C55E")),
                        builds = (1 until autoAdvanceMs.size).map { beat ->
                            Build.Change(
                                beat = beat,
                                durationMs = 60,
                                curve = Curve.Linear,
                                set = buildJsonObject { putJsonObject("frame") { put("x", 20.0 + beat * 30.0) } },
                            )
                        },
                    ),
                ),
            ),
        ),
    )

    private fun harness(doc: DeckDocument, session: () -> RenderSession = { RenderSession.forPresent(documentProvider = { doc }) }) =
        DocumentStageHarness(
            initialDocument = doc,
            initialConfig = DocumentRenderConfig(baseDensity = 1f, fontsDir = bundledFontsDirPath()),
            extraOverlayContent = { _, animatic -> AutoAdvanceEffect(animatic = animatic, session = session()) },
        )

    /** Pumps frames for about [ms] of real time, so pending timers can run out. */
    private fun DocumentStageHarness.waitMs(ms: Long) {
        val end = System.nanoTime() + ms * 1_000_000L
        while (System.nanoTime() < end) {
            settle(1, stepNanos = 15_000_000L)
            Thread.sleep(10)
        }
    }

    private fun DocumentStageHarness.clickForward() {
        settle(8, stepNanos = 20_000_000L)
        advanceToRest(AdvanceDirection.Forward, stepMs = 10L)
    }

    @Test
    fun aRestartWhileTheBeatRestsKeepsItsPendingTimer() {
        val doc = deck(null, 400, null)
        val sessionA = RenderSession.forPresent(documentProvider = { doc })
        val sessionB = RenderSession.forPresent(documentProvider = { doc })
        var current by mutableStateOf(sessionA)
        harness(doc, session = { current }).use { h ->
            h.clickForward()
            assertEquals(Storyboard.Index(0, 1), h.animatic.currentIndex)

            // Something unrelated restarts the effect while beat 1 rests with its timer pending.
            h.onUiThread { current = sessionB }
            h.waitMs(900)

            assertEquals(Storyboard.Index(0, 2), h.animatic.currentIndex, "A restart at rest must not cancel the pending timer")
        }
    }

    @Test
    fun zeroMsTimersChainAcrossBeatsReachedByAutoAdvance() {
        harness(deck(null, 0, 0, null)).use { h ->
            h.clickForward()
            h.waitMs(600)
            assertEquals(Storyboard.Index(0, 3), h.animatic.currentIndex)
        }
    }

    @Test
    fun timedTimersChainAcrossBeatsReachedByAutoAdvance() {
        harness(deck(null, 100, 100, null)).use { h ->
            h.clickForward()
            h.waitMs(1_000)
            assertEquals(Storyboard.Index(0, 3), h.animatic.currentIndex)
        }
    }

    @Test
    fun aSlideWithATransitionAndAFirstBuildStillRunsItsTimer() {
        fun slide(id: String, vararg autoAdvanceMs: Int?) = SlideSpec(
            id = id,
            beats = autoAdvanceMs.map { BeatSpec(autoAdvanceMs = it) },
            transition = TransitionSpec(type = TransitionType.Push, durationMs = 200),
            nodes = listOf(
                NodeSpec(
                    id = "$id-dot",
                    frame = FrameSpec(x = 20.0, y = 20.0, w = 40.0, h = 40.0),
                    shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#22C55E")),
                    builds = listOf(Build.Enter(beat = 0, effect = "dissolve", durationMs = 200)),
                ),
            ),
        )
        val doc = DeckDocument(
            id = "auto-advance-transition",
            stage = compactStage(200, 120),
            slides = listOf(slide("s1", null), slide("s2", 100, null)),
        )
        harness(doc).use { h ->
            h.settle(8, stepNanos = 20_000_000L)
            val playedMs = h.advanceToRest(AdvanceDirection.Forward, stepMs = 10L)
            assertTrue(playedMs.size >= 2, "The step must play the transition and then the build: $playedMs")
            h.waitMs(900)
            assertEquals(Storyboard.Index(1, 1), h.animatic.currentIndex, "Slide 2's first beat must run its timer")
        }
    }

    @Test
    fun steppingForwardByHandDuringTheTimerCancelsIt() {
        harness(deck(null, 500, null, null)).use { h ->
            h.clickForward()
            h.advanceToRest(AdvanceDirection.Forward, stepMs = 10L)
            assertEquals(Storyboard.Index(0, 2), h.animatic.currentIndex)
            h.waitMs(1_000)
            assertEquals(Storyboard.Index(0, 2), h.animatic.currentIndex, "Beat 1's timer must not fire after a manual step")
        }
    }

    @Test
    fun steppingBackDuringTheTimerCancelsIt() {
        harness(deck(null, 500, null)).use { h ->
            h.clickForward()
            h.advanceToRest(AdvanceDirection.Backward, stepMs = 10L)
            assertEquals(Storyboard.Index(0, 0), h.animatic.currentIndex)
            h.waitMs(1_000)
            assertEquals(Storyboard.Index(0, 0), h.animatic.currentIndex)
        }
    }

    @Test
    fun scrubbingDuringTheTimerCancelsIt() {
        harness(deck(null, 500, null)).use { h ->
            h.clickForward()
            val beat1 = h.valueStateIndex(0, 1)
            h.seekSegment(beat1, 0f, rebuildScene = true)
            h.waitMs(1_000)
            assertEquals(Storyboard.Index(0, 1), h.animatic.currentIndex, "A scrub onto the resting beat must cancel its timer")
        }
    }

    @Test
    fun scrubbingInPlaceDuringTheTimerCancelsIt() {
        harness(deck(null, 500, null)).use { h ->
            h.clickForward()
            val beat0 = h.valueStateIndex(0, 0)
            h.seekSegment(beat0, 0.5f, rebuildScene = false)
            h.seekSegment(h.valueStateIndex(0, 1), 0f, rebuildScene = false)
            h.waitMs(1_000)
            assertEquals(Storyboard.Index(0, 1), h.animatic.currentIndex, "An in-place scrub must cancel the timer")
        }
    }

    @Test
    fun leavingPresentDuringTheTimerCancelsIt() {
        val doc = deck(null, 500, null)
        val session = RenderSession.forPresent(documentProvider = { doc })
        var enabled by mutableStateOf(true)
        DocumentStageHarness(
            initialDocument = doc,
            initialConfig = DocumentRenderConfig(baseDensity = 1f, fontsDir = bundledFontsDirPath()),
            extraOverlayContent = { _, animatic -> AutoAdvanceEffect(animatic = animatic, session = session, enabled = enabled) },
        ).use { h ->
            h.clickForward()
            // Present ends (Studio opens) while beat 1's timer is pending.
            h.onUiThread { enabled = false }
            h.waitMs(1_000)
            assertEquals(Storyboard.Index(0, 1), h.animatic.currentIndex, "Leaving Present must cancel the pending timer")
        }
    }

    /** Changes the number of slides, as a save of the deck file by another program can, on a stage that [prepare] moved. */
    private fun changeSlidesDuringTheShow(
        prepare: DocumentStageHarness.() -> Unit,
        change: (DeckDocument) -> DeckDocument,
        check: DocumentStageHarness.() -> Unit,
    ) {
        val timed = deck(null, 500, null)
        val next = SlideSpec(id = "s2", beats = listOf(BeatSpec(), BeatSpec(autoAdvanceMs = 100), BeatSpec()))
        var doc by mutableStateOf(timed.copy(slides = timed.slides + next))
        val session = RenderSession.forPresent(documentProvider = { doc })
        DocumentStageHarness(
            initialDocument = doc,
            initialConfig = DocumentRenderConfig(baseDensity = 1f, fontsDir = bundledFontsDirPath()),
            existingSession = session,
            extraOverlayContent = { _, animatic -> AutoAdvanceEffect(animatic = animatic, session = session) },
        ).use { h ->
            h.settle(8, stepNanos = 20_000_000L)
            h.prepare()
            val before = h.animatic
            h.onUiThread { doc = change(doc) }
            h.settle(4)
            assertNotSame(before, h.animatic, "The change builds a new animatic")
            h.check()
        }
    }

    private fun DeckDocument.withASlideAtTheEnd() = copy(slides = slides + SlideSpec(id = "new", beats = listOf(BeatSpec())))

    @Test
    fun aSlideAddedDuringTheTimerKeepsTheShowGoing() = changeSlidesDuringTheShow(
        prepare = {
            clickForward()
            assertEquals(Storyboard.Index(0, 1), animatic.currentIndex)
        },
        change = { it.withASlideAtTheEnd() },
        check = {
            assertEquals(Storyboard.Index(0, 1), animatic.currentIndex, "The stage stays on its step")
            waitMs(1_200)
            assertEquals(Storyboard.Index(0, 2), animatic.currentIndex, "The timed step still moves on")
        },
    )

    @Test
    fun aSlideAddedDuringTheStepToATimedBeatKeepsTheShowGoing() = changeSlidesDuringTheShow(
        prepare = {
            onUiThread { scope.launch { animatic.advance(AdvanceDirection.Forward) } }
            var frames = 0
            while (onUiThread { animatic.activeFraction } <= 0f && frames++ < 50) settle(1, stepNanos = 5_000_000L)
            assertEquals(Storyboard.Index(0, 0), animatic.currentIndex, "The step still plays")
            assertEquals(Storyboard.Index(0, 1), animatic.targetIndex)
        },
        change = { it.withASlideAtTheEnd() },
        check = {
            waitMs(1_200)
            assertEquals(Storyboard.Index(0, 2), animatic.currentIndex, "The timed step still moves on")
        },
    )

    @Test
    fun aSlideAddedAfterSteppingBackStartsNoTimer() = changeSlidesDuringTheShow(
        prepare = {
            clickForward()
            advanceToRest(AdvanceDirection.Forward, stepMs = 10L)
            advanceToRest(AdvanceDirection.Backward, stepMs = 10L)
            assertEquals(Storyboard.Index(0, 1), animatic.currentIndex)
        },
        change = { it.withASlideAtTheEnd() },
        check = {
            waitMs(1_200)
            assertEquals(Storyboard.Index(0, 1), animatic.currentIndex, "A step reached by Previous stays")
        },
    )

    @Test
    fun theSlideShownInPlaceOfADeletedOneStartsNoTimer() = changeSlidesDuringTheShow(
        prepare = { clickForward() },
        change = { it.copy(slides = it.slides.drop(1)) },
        check = {
            assertEquals(Storyboard.Index(0, 1), animatic.currentIndex, "Slide s2 shows its own timed step")
            waitMs(1_200)
            assertEquals(Storyboard.Index(0, 1), animatic.currentIndex, "The show did not step to it")
        },
    )
}
