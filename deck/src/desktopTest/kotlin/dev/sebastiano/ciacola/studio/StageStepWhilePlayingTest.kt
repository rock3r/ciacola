package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.buildFoundationTestStoryboard
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** A step to another Build Step or slide while something plays: a step's own animation, or an open loop. */
@OptIn(ExperimentalTestApi::class)
class StageStepWhilePlayingTest {
    private val specimens = deckSpecimens {
        specimen("demo.steps", label = "Steps") {
            loop(name = "pulse", label = "Pulse", periodMs = 1_000L)
            content {}
        }
    }

    private val deck = DeckDocument(
        id = "step-while-playing",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                transition = TransitionSpec(type = TransitionType.Dissolve, durationMs = 600),
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "line",
                        frame = FrameSpec(100.0, 100.0, 1400.0, 100.0),
                        text = TextPayload(value = RichTextValue.Plain("A line")),
                        builds = listOf(Build.Enter(beat = 1, effect = "fade", durationMs = 400)),
                    ),
                    NodeSpec(id = "loop", frame = FrameSpec(100.0, 500.0, 200.0, 200.0), specimen = SpecimenPayload(ref = "demo.steps")),
                ),
            ),
            SlideSpec(id = "s2", beats = listOf(BeatSpec())),
        ),
    )
    private val store = createLoadedTestDeckStore(deck)
    private val controller = DocumentTimelineController(store = store, specimens = specimens)
    private lateinit var animatic: Animatic
    private lateinit var scope: CoroutineScope

    private fun ComposeUiTest.showStage() {
        val storyboard = buildFoundationTestStoryboard(document = deck, store = store, specimens = specimens)
        setContent {
            scope = rememberCoroutineScope()
            animatic = rememberAnimatic(storyboard = { storyboard })
            TimelineAnimaticSyncEffects(controller, animatic, appScope = scope)
            Box(Modifier.size(480.dp, 270.dp)) { Easel(animatic) }
        }
        waitForIdle()
        mainClock.autoAdvance = false
    }

    @Test
    fun nextPressedAgainWhileTheLastStepPlaysStaysOnTheSlide() = runComposeUiTest {
        showStage()
        runOnIdle {
            controller.playCurrentSlideOnly = true
            controller.stepBeat(1)
        }
        var frames = 0
        while (animatic.activeFraction <= 0f && frames++ < 60) mainClock.advanceTimeByFrame()
        assertTrue(animatic.activeFraction > 0f, "the last step plays")
        assertEquals(Storyboard.Index(0, 1), animatic.targetIndex)

        runOnIdle { controller.stepBeat(1) }
        mainClock.advanceTimeBy(3_000)

        assertEquals(Storyboard.Index(0, 1), animatic.currentIndex, "Keep on Slide holds the stage on the slide")
        assertEquals("s1", controller.currentPresentedSlideId)
    }

    @Test
    fun thePlayheadFollowsAStepToAnotherSlideWhileAnOpenLoopPlays() = runComposeUiTest {
        showStage()
        runOnIdle { scope.launch { animatic.jumpTo(Storyboard.Index(0, 1)) } }
        mainClock.advanceTimeBy(500)
        runOnIdle {
            controller.enterLoopSubComp("demo.steps/pulse")
            controller.togglePlayback()
        }
        mainClock.advanceTimeBy(200)
        assertEquals("demo.steps/pulse", controller.activeSubCompLoopId)

        runOnIdle { scope.launch { animatic.advance(AdvanceDirection.Forward) } }
        mainClock.advanceTimeBy(3_000)

        assertEquals(Storyboard.Index(1, 0), animatic.currentIndex)
        assertTrue(controller.isPlaying, "the loop still plays")
        assertPlayheadIsOnTheStep()

        runOnIdle { controller.exitLoopSubComp() }
        mainClock.advanceTimeBy(500)
        assertEquals(Storyboard.Index(1, 0), animatic.currentIndex)
        assertPlayheadIsOnTheStep()
    }

    private fun assertPlayheadIsOnTheStep() {
        val step = controller.snapshot.snapshot.eventBeats.first { it.sceneIndex == 1 && it.frameIndex == 0 }
        assertEquals(step.timeMs, controller.playheadMs, "the playhead is on the step that the stage shows")
        assertEquals("s2", controller.currentPresentedSlideId)
    }
}
