package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * Real-window check that Next and Previous Build Step across a slide boundary keep the Timeline's
 * zoom in the `Slide` scope. Slide 1 has six build steps and slide 2 has two, so fitting each slide
 * would give two very different scales. The test clicks the toolbar buttons and reads the ruler
 * scale (the pixel distance between two ruler ticks one second apart) and the playhead position.
 */
class TimelineStableSlideZoomSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun text(id: String, value: String, y: Double, beat: Int? = null) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 100.0, y = y, w = 1400.0, h = 90.0),
        text = TextPayload(RichTextValue.Plain(value)),
        builds = listOfNotNull(beat?.let { Build.Enter(beat = it, effect = "fade", durationMs = 700) }),
    )

    private val deck = DeckDocument(
        id = "stable-zoom-fixture",
        title = "Stable zoom fixture",
        slides = listOf(
            SlideSpec(
                id = "six",
                title = "Six steps",
                beats = List(6) { BeatSpec() },
                nodes = listOf(text("six:title", "Six build steps", 80.0)) +
                    (1..5).map { text("six:$it", "Step $it", 80.0 + it * 140.0, beat = it) },
                transition = TransitionSpec(type = TransitionType.Dissolve, durationMs = 400),
            ),
            SlideSpec(
                id = "two",
                title = "Two steps",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(text("two:title", "Two build steps", 80.0), text("two:1", "Step 1", 300.0, beat = 1)),
                transition = TransitionSpec(type = TransitionType.Dissolve, durationMs = 400),
            ),
            SlideSpec(
                id = "end",
                title = "End",
                beats = listOf(BeatSpec()),
                nodes = listOf(text("end:title", "The end", 80.0)),
            ),
        ),
    )

    /** Pixels between two ruler ticks one second apart on the docked Timeline. */
    private fun QaStudio.rulerSecondPx(): Float =
        controller.viewport.xForTime(1_000f, TimelineSurface.Docked) - controller.viewport.xForTime(0f, TimelineSurface.Docked)

    private fun QaStudio.playheadX(): Float = controller.viewport.xForTime(controller.playheadMs.toFloat(), TimelineSurface.Docked)

    @Test
    fun buildStepsAcrossASlideBoundaryKeepTheSlideScopeZoom(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(
            preset = DeckThemePreset.StageDark,
            timelineDocked = true,
            timelineExpanded = true,
            worker = "stable-zoom",
            documentFactory = { deck to deckSpecimens {} },
        )
        with(studio) {
            openTimeline()
            automator.click(automator.waitForNode(tag = "ciacola-timeline-filter-current", timeout = 5.seconds))
            settle()
            assertEquals(TimelineTrackFilterMode.CurrentSlide, controller.trackFilterMode)
            restOnBeat(sceneIndex = 0, frameIndex = 5)
            waitForWindowVisualIdle()

            val next = automator.waitForNode(tag = "ciacola-timeline-next-beat", timeout = 5.seconds)
            val previous = automator.waitForNode(tag = "ciacola-timeline-prev-beat", timeout = 5.seconds)
            val startScale = rulerSecondPx()
            val samples = mutableListOf<Triple<Int, Float, Float>>()
            fun sample() = samples.add(Triple(controller.currentPresentedSceneIndex, rulerSecondPx(), playheadX()))

            record(name = "timeline-stable-zoom", fps = 20) {
                delay(500)
                repeat(2) {
                    automator.click(next)
                    settle()
                    delay(900)
                    sample()
                    automator.click(previous)
                    settle()
                    delay(900)
                    sample()
                }
            }

            val widthPx = controller.viewport.viewportWidthPx(TimelineSurface.Docked)
            assertEquals(listOf(1, 0, 1, 0), samples.map { it.first }, "The steps must cross the slide boundary each time")
            for ((scene, scale, playhead) in samples) {
                assertEquals(startScale, scale, 0.01f, "Ruler scale changed on slide ${scene + 1}")
                assertTrue(playhead in 0f..widthPx, "Playhead off screen on slide ${scene + 1}: x=$playhead of $widthPx")
            }
        }
    }
}
