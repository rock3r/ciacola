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
import dev.sebastiano.ciacola.qa.findSkiaLayer
import dev.sebastiano.ciacola.qa.runOnEdt
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * Real-window check that a build step with `autoAdvanceMs` rests on the Timeline for that delay,
 * not for the click hold. Slide 1 auto-advances after 200 ms on its first two build steps and
 * waits for a click on the third. Set `CIACOLA_SPECTRE_CAPTURE_DIR` to save the Timeline panel.
 */
class TimelineAutoAdvanceHoldSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun text(id: String, value: String, y: Double, beat: Int? = null) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 100.0, y = y, w = 1400.0, h = 100.0),
        text = TextPayload(RichTextValue.Plain(value)),
        builds = listOfNotNull(beat?.let { Build.Enter(beat = it, effect = "fade") }),
    )

    private val deck = DeckDocument(
        id = "auto-advance-hold-fixture",
        title = "Auto-advance hold fixture",
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "Auto-advance",
                beats = listOf(
                    BeatSpec(autoAdvanceMs = 200),
                    BeatSpec(autoAdvanceMs = 200),
                    BeatSpec(),
                    BeatSpec(),
                ),
                nodes = listOf(
                    text("title", "Auto-advance after 200 ms", 100.0),
                    text("one", "Arrives 200 ms after the title", 300.0, beat = 1),
                    text("two", "Arrives 200 ms after that", 500.0, beat = 2),
                    text("three", "Waits for a click", 700.0, beat = 3),
                ),
                transition = TransitionSpec(type = TransitionType.Dissolve, durationMs = 400),
            ),
            SlideSpec(
                id = "s2",
                title = "Next",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(text("tail", "Closing words", 400.0, beat = 1)),
            ),
        ),
    )

    private suspend fun QaStudio.captureTimeline(name: String) {
        capture("$name-window.png")
        val dir = captureDir ?: return
        val image = screenshot(settleDelayMs = 40L)
        val panel = automator.findOneByTestTag("ciacola-doc-timeline-panel")?.boundsOnScreen ?: return
        val (origin, layerWidth) = runOnEdt { checkNotNull(findSkiaLayer(window)).let { it.locationOnScreen to it.width } }
        val scale = image.width.toDouble() / layerWidth
        val x = ((panel.x - origin.x) * scale).roundToInt().coerceIn(0, image.width - 1)
        val y = ((panel.y - origin.y) * scale).roundToInt().coerceIn(0, image.height - 1)
        val w = (panel.width * scale).roundToInt().coerceAtMost(image.width - x)
        val h = (panel.height * scale).roundToInt().coerceAtMost(image.height - y)
        ImageIO.write(image.getSubimage(x, y, w, h), "png", File(dir, "$name.png"))
    }

    @Test
    fun autoAdvanceBuildStepsRestForTheirDelay(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(
            preset = DeckThemePreset.StageDark,
            timelineDocked = true,
            timelineExpanded = true,
            worker = "auto-advance-hold",
            documentFactory = { deck to deckSpecimens {} },
        )
        with(studio) {
            openTimeline()
            onUi {
                controller.setTrackFilter(TimelineTrackFilterMode.AllSlides)
                controller.fitCurrentScope(TimelineSurface.Docked)
            }
            settle()
            waitForWindowVisualIdle()
            captureTimeline("timeline-auto-advance-hold")

            val spans = controller.snapshot.snapshot.stateSpans
            fun holdMs(beat: Int) = spans.single { it.isHold && it.sceneIndex == 0 && it.frameIndex == beat }.durationMs
            assertEquals(listOf(200, 200, 1_500), (0..2).map(::holdMs), "Holds follow autoAdvanceMs on screen")
        }
    }
}
