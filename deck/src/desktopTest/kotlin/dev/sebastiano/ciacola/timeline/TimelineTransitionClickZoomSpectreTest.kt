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
 * Real-window check that clicking a transition block in the Timeline's header band keeps the zoom,
 * in both the `Slide` and the `All` scope. Each scope starts from its Fit zoom, where the 400 ms
 * transition block is narrow. The test reads the ruler scale (the pixel distance between two ruler
 * ticks one second apart) before and after each click.
 */
class TimelineTransitionClickZoomSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun text(id: String, value: String, y: Double, beat: Int? = null) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 100.0, y = y, w = 1400.0, h = 90.0),
        text = TextPayload(RichTextValue.Plain(value)),
        builds = listOfNotNull(beat?.let { Build.Enter(beat = it, effect = "fade", durationMs = 700) }),
    )

    private val deck = DeckDocument(
        id = "transition-click-zoom-fixture",
        title = "Transition click zoom fixture",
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

    private suspend fun QaStudio.fitScope() {
        onUi { controller.fitCurrentScope(TimelineSurface.Docked) }
        settle()
    }

    @Test
    fun clickingATransitionBlockKeepsTheZoomInBothScopes(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(
            preset = DeckThemePreset.StageDark,
            timelineDocked = true,
            timelineExpanded = true,
            worker = "transition-click-zoom",
            documentFactory = { deck to deckSpecimens {} },
        )
        with(studio) {
            openTimeline()
            automator.click(automator.waitForNode(tag = "ciacola-timeline-filter-current", timeout = 5.seconds))
            settle()
            assertEquals(TimelineTrackFilterMode.CurrentSlide, controller.trackFilterMode)
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            fitScope()
            waitForWindowVisualIdle()

            val pillTag = "ciacola-header-transition-six-two"
            val widthPx = controller.viewport.viewportWidthPx(TimelineSurface.Docked)
            val samples = mutableListOf<Triple<TimelineTrackFilterMode, Float, Float>>()
            suspend fun clickTransition() {
                val before = rulerSecondPx()
                val pill = automator.waitForNode(tag = pillTag, timeout = 5.seconds)
                // A real pointer click, as a user makes it.
                awtClick(pill.centerOnScreen)
                settle()
                delay(900)
                samples.add(Triple(controller.trackFilterMode, before, rulerSecondPx()))
                assertEquals(DocumentTimelineSelection.TransitionHeader("six", "two"), controller.selection)
                val header = controller.snapshot.transitionHeaders.first { it.fromSlideId == "six" }
                for (ms in listOf(header.startMs, header.startMs + header.segmentMs)) {
                    val x = controller.viewport.xForTime(ms.toFloat(), TimelineSurface.Docked)
                    assertTrue(x in 0f..widthPx, "Transition edge at ${ms}ms off screen in ${controller.trackFilterMode}: x=$x of $widthPx")
                }
            }

            record(name = "timeline-transition-click-zoom", fps = 20) {
                delay(500)
                clickTransition()
                automator.click(automator.waitForNode(tag = "ciacola-timeline-filter-all", timeout = 5.seconds))
                settle()
                assertEquals(TimelineTrackFilterMode.AllSlides, controller.trackFilterMode)
                fitScope()
                delay(500)
                clickTransition()
            }

            assertEquals(listOf(TimelineTrackFilterMode.CurrentSlide, TimelineTrackFilterMode.AllSlides), samples.map { it.first })
            for ((mode, before, after) in samples) {
                assertEquals(before, after, 0.01f, "Clicking a transition changed the ruler scale in the $mode scope")
            }
        }
    }
}
