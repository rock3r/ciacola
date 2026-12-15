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
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * Real-window check of the vertical guides behind the track rows: a full line at each slide
 * boundary, a dotted line at each build step, and a faint purple column over the Magic Move
 * transition. It samples pixels in the empty part of the track list, below the last row, in the
 * dark and the light theme, and saves a capture of each.
 */
class TimelineBoundaryGuidesSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun text(id: String, value: String, y: Double, builds: List<Build> = emptyList()) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 100.0, y = y, w = 1400.0, h = 100.0),
        text = TextPayload(RichTextValue.Plain(value)),
        builds = builds,
    )

    private val deck = DeckDocument(
        id = "boundary-guides-fixture",
        title = "Boundary guides fixture",
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "Curse #3",
                beats = listOf(BeatSpec(), BeatSpec(), BeatSpec(), BeatSpec()),
                nodes = listOf(
                    text("title", "Select mid-fade", 100.0),
                    text("one", "Tides pull the boats", 300.0, listOf(Build.Enter(beat = 1, effect = "fade"))),
                    text("two", "Ghost characters", 500.0, listOf(Build.Enter(beat = 2, effect = "fade"))),
                    text("three", "One more line", 700.0, listOf(Build.Exit(beat = 3, effect = "fade"))),
                ),
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 600),
            ),
            SlideSpec(
                id = "s2",
                title = "67 ghost characters",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    text("title", "Select mid-fade", 160.0),
                    text("tail", "Closing words", 400.0, listOf(Build.Enter(beat = 1, effect = "fade"))),
                ),
            ),
        ),
    )

    private data class Probe(val image: BufferedImage, val laneLeftPx: Int, val sampleY: Int)

    private suspend fun QaStudio.probe(): Probe {
        val image = screenshot(settleDelayMs = 80L)
        val list = checkNotNull(automator.findOneByTestTag("ciacola-doc-timeline-track-list")?.boundsOnScreen) {
            "The track list has no screen bounds"
        }
        val (origin, layerWidth) = runOnEdt { checkNotNull(findSkiaLayer(window)).let { it.locationOnScreen to it.width } }
        val scale = image.width.toDouble() / layerWidth
        val laneStartPx = ((controller.viewport.layerColumnWidthDp + 5f) * scale).toFloat()
        val laneLeftPx = floor((list.x - origin.x) * scale + laneStartPx).toInt()
        // A few points above the bottom of the list, where no row and no bar covers the guides. On a
        // short window the rows fill the list down to its bottom, so use the top of the last row
        // instead: the lane keeps 4 dp clear above its bars there.
        val listBottom = list.y + list.height
        val rows = automator.allNodes()
            .filter { it.testTag?.startsWith("ciacola-doc-track-row-") == true }
            .mapNotNull { it.boundsOnScreen }
            .filter { it.height > 1 && it.y + 2 < listBottom - 2 }
        val lastRowBottom = rows.maxOfOrNull { it.y + it.height } ?: list.y
        val sampleYPt = if (listBottom - lastRowBottom >= 10) listBottom - 6 else rows.maxOf { it.y } + 2
        val sampleY = ((sampleYPt - origin.y) * scale).roundToInt()
        return Probe(image, laneLeftPx, sampleY)
    }

    private fun channelDiff(a: Int, b: Int): Int = maxOf(
        abs(((a ushr 16) and 0xFF) - ((b ushr 16) and 0xFF)),
        abs(((a ushr 8) and 0xFF) - ((b ushr 8) and 0xFF)),
        abs((a and 0xFF) - (b and 0xFF)),
    )

    private fun Probe.rgb(x: Int) = image.getRGB(x.coerceIn(0, image.width - 1), sampleY)

    /** Whether one of the pixels around lane x [x] differs from the plain background at [bgX]. */
    private fun Probe.lineVisibleAt(x: Float, bgX: Float): Boolean {
        val bg = rgb(laneLeftPx + bgX.roundToInt())
        return (-1..1).any { d -> channelDiff(rgb(laneLeftPx + floor(x).toInt() + d), bg) >= 3 }
    }

    private suspend fun QaStudio.assertGuidesDrawn(themeName: String) {
        // The positions come from the same snapshot headers that the header band draws.
        val snapshot = controller.snapshot
        fun x(ms: Int) = controller.viewport.xForTime(ms.toFloat(), TimelineSurface.Docked)
        val slideStartX = x(snapshot.beatHeaders.filter { it.sceneIndex == 0 }.minOf { it.startMs })
        val beatX = x(snapshot.beatHeaders.single { it.sceneIndex == 0 && it.beatIndex == 1 }.startMs)
        val transition = snapshot.transitionHeaders.single()
        val t0 = x(transition.startMs)
        val t1 = x(transition.startMs + transition.segmentMs)
        val probe = probe()
        val laneWidth = (probe.image.width - probe.laneLeftPx).toFloat()
        assertTrue(slideStartX >= 0f && t1 <= laneWidth && t1 - t0 >= 12f, "$themeName: guides are in view ($slideStartX, $t0..$t1)")
        // A plain background point: halfway between the slide start and its first build step.
        val bgX = (slideStartX + beatX) / 2f
        assertTrue(probe.lineVisibleAt(slideStartX, bgX), "$themeName: the slide boundary line is drawn")
        assertTrue(probe.lineVisibleAt(t0, bgX), "$themeName: the slide end line is drawn at the transition start")
        // A dotted line has gaps: check a few rows up for at least one dot.
        val beatDrawn = (0..4).any { dy -> probe.copy(sampleY = probe.sampleY - dy).lineVisibleAt(beatX, bgX) }
        assertTrue(beatDrawn, "$themeName: the build step line is drawn")
        val bg = probe.rgb(probe.laneLeftPx + bgX.roundToInt())
        val inTransition = probe.rgb(probe.laneLeftPx + ((t0 + t1) / 2f).roundToInt())
        val tint = channelDiff(inTransition, bg)
        assertTrue(tint in 2..40, "$themeName: the transition column is a faint tint (diff $tint)")
        // Purple pulls blue above green, on a dark and on a light background alike.
        fun blueOverGreen(argb: Int) = (argb and 0xFF) - ((argb ushr 8) and 0xFF)
        assertTrue(blueOverGreen(inTransition) > blueOverGreen(bg), "$themeName: the transition tint leans purple")
    }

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
    fun guidesMarkSlidesBuildStepsAndTransitionsInBothThemes(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(
            preset = DeckThemePreset.StageDark,
            timelineDocked = true,
            timelineExpanded = true,
            worker = "boundary-guides",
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
            assertGuidesDrawn("Dark")
            captureTimeline("timeline-guides-dark")

            onUi { controller.setTrackFilter(TimelineTrackFilterMode.CurrentSlide) }
            settle()
            waitForWindowVisualIdle()
            captureTimeline("timeline-guides-dark-this-slide")

            setThemePreset(DeckThemePreset.KeynoteLight)
            onUi {
                controller.setTrackFilter(TimelineTrackFilterMode.AllSlides)
                controller.fitCurrentScope(TimelineSurface.Docked)
            }
            settle()
            waitForWindowVisualIdle()
            assertGuidesDrawn("Light")
            captureTimeline("timeline-guides-light")
        }
    }
}
