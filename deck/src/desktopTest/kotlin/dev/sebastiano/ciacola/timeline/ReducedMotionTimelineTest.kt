package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.LaunchedEffect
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
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.rememberDocumentStoryboard
import dev.sebastiano.ciacola.studio.TimelineAnimaticSyncEffects
import dev.sebastiano.ciacola.theme.REDUCED_MOTION_FADE_DURATION_MS
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** With reduced motion the stage plays short steps, while the timeline keeps the timing saved in the deck. */
@OptIn(ExperimentalTestApi::class)
class ReducedMotionTimelineTest {

    private val document = DeckDocument(
        id = "reduced-motion",
        title = "Reduced motion",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "line",
                        frame = FrameSpec(x = 100.0, y = 100.0, w = 800.0, h = 100.0),
                        text = TextPayload(RichTextValue.Plain("One line")),
                        builds = listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 800, delayMs = 400)),
                    ),
                ),
            ),
        ),
    )

    private val store = createLoadedTestDeckStore(document)
    private val controller = DocumentTimelineController(store)
    private lateinit var animatic: Animatic
    private lateinit var scope: CoroutineScope
    private var reducedMotion by mutableStateOf(true)

    /** Where the playhead goes at the moment the setting changes, just before the stage hears about it. */
    private var seekOnChangeMs: Int? = null

    private fun ComposeUiTest.showStage() {
        setContent {
            scope = rememberCoroutineScope()
            val session = remember { RenderSession.forPresent(store = store, freeClockMillis = { 0L }) }
            val storyboard = rememberDocumentStoryboard(session, DocumentRenderConfig(themeName = "dark", reducedMotion = reducedMotion))
            animatic = rememberAnimatic(storyboard = { storyboard })
            LaunchedEffect(reducedMotion) { seekOnChangeMs?.let { controller.seekToMs(it, isTimelineScrub = true) } }
            TimelineAnimaticSyncEffects(controller, animatic, scope, reducedMotion = reducedMotion)
            Box(Modifier.size(480.dp, 270.dp)) { Easel(animatic) }
        }
        settle()
    }

    private fun ComposeUiTest.settle() {
        mainClock.advanceTimeBy(600)
        waitForIdle()
    }

    private fun step() = controller.snapshot.snapshot.stateSpans.single { !it.isHold && !it.isBoundary && it.durationMs > 0 }

    /** Parks the playhead inside the step, a third of the way. */
    private fun ComposeUiTest.park(): Int {
        val parkedMs = step().startMs + step().durationMs / 3
        runOnIdle { controller.seekToMs(parkedMs, isTimelineScrub = true) }
        settle()
        return parkedMs
    }

    private fun assertStageIsAt(playheadMs: Int, stepMs: Int) {
        assertEquals(playheadMs, controller.playheadMs, "The playhead")
        val (state, fraction) = controller.snapshot.snapshot.stateFractionForTimeMs(playheadMs)
        assertEquals(state, animatic.activeFromStateIndex, "The step on stage")
        assertTrue(abs(fraction - animatic.activeFraction) <= 0.01f, "The stage is at ${animatic.activeFraction}, not at $fraction")
        assertEquals(stepMs.toLong(), animatic.effectiveDurationNanos() / 1_000_000, "The length of the step on stage")
    }

    @Test
    fun `the stage plays a short step while the timeline shows its saved length`() = runComposeUiTest {
        showStage()
        assertEquals(1200, step().durationMs, "The step in the timeline")

        assertStageIsAt(park(), stepMs = REDUCED_MOTION_FADE_DURATION_MS)

        runOnIdle { scope.launch { animatic.advance(AdvanceDirection.Forward) } }
        settle()
        settle()
        assertEquals(1, animatic.currentIndex.frameIndex, "Next finishes the step")
        assertTrue(controller.playheadMs >= step().startMs + step().durationMs, "The playhead is after the step: ${controller.playheadMs}")
    }

    @Test
    fun `a stage parked inside a step takes its new length when the setting changes`() = runComposeUiTest {
        showStage()
        val parkedMs = park()

        reducedMotion = false
        settle()
        assertStageIsAt(parkedMs, stepMs = 1200)

        reducedMotion = true
        settle()
        assertStageIsAt(parkedMs, stepMs = REDUCED_MOTION_FADE_DURATION_MS)
    }

    @Test
    fun `a stage takes its new length when the setting changes while the playhead moves`() = runComposeUiTest {
        showStage()
        val movedMs = park() + 60
        seekOnChangeMs = movedMs

        reducedMotion = false
        settle()
        assertStageIsAt(movedMs, stepMs = 1200)
    }
}
