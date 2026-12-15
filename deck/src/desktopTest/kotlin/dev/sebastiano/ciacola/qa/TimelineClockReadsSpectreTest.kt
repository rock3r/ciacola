@file:OptIn(ComposeToolingApi::class)

package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.tooling.ComposeToolingApi
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.timeline.TimelineSurface
import dev.sebastiano.spectre.testing.runSpectreTest
import java.io.File
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * The transport bar's playhead readout and the header band read the playhead, the scroll and the
 * zoom in the layout and draw phases (#226). In a real Studio window on the sample deck, in the dark
 * and the light theme, this test scrubs to fixed times (with the whole deck in view and zoomed in),
 * plays the deck and pauses, and checks that the readout follows the playhead.
 *
 * With `CIACOLA_SPECTRE_CAPTURE_DIR` set, it saves the transport bar and the header band at each
 * state. Run it before and after a change: the crops at the fixed times must be the same pixels.
 * Each path is printed as `TIMELINE_CLOCK_EVIDENCE`.
 */
class TimelineClockReadsSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun theReadoutAndTheHeaderFollowThePlayheadInTheDarkTheme(): Unit = runSpectreTest(timeout = 240.seconds) {
        drive(DeckThemePreset.StageDark, "dark")
    }

    @Test
    fun theReadoutAndTheHeaderFollowThePlayheadInTheLightTheme(): Unit = runSpectreTest(timeout = 240.seconds) {
        drive(DeckThemePreset.KeynoteLight, "light")
    }

    private suspend fun drive(preset: DeckThemePreset, theme: String) {
        val studio = qa.launchStudio(preset = preset, deckId = "foundation", worker = "timeline-clock-$theme")
        try {
            with(studio) {
                settle()
                openTimeline()
                val totalMs = onUi { controller.snapshot.snapshot.totalDurationMs }
                assertTrue(totalMs > 2_000, "the sample deck has a timeline")
                val times = listOf(totalMs / 7, totalMs / 3, totalMs * 3 / 5)

                // Scrubbing, the whole deck in view.
                onUi { controller.viewport.zoomToFit(TimelineSurface.Docked) }
                val scrubbed = times.mapIndexed { i, ms ->
                    scrubTo(ms)
                    saveCrops("$theme-scrub-$i")
                    readout()
                }
                println("TIMELINE_CLOCK_READOUT $theme scrubbed=$scrubbed")
                assertTrue(scrubbed.all { " · Slide " in it } && scrubbed.distinct().size == times.size, "the readout shows each scrubbed time: $scrubbed")

                // Scrubbing, zoomed in and scrolled, so the band shows only some of its ticks and seams.
                onUi {
                    controller.viewport.setZoomDpPerMs(0.3f, anchorX = 0f, surface = TimelineSurface.Docked)
                    controller.viewport.scrollHorizontallyTo(0f, TimelineSurface.Docked)
                }
                scrubTo(times[0])
                onUi { controller.viewport.userScrollHorizontallyBy(120f, TimelineSurface.Docked) }
                settle()
                saveCrops("$theme-zoomed")
                onUi { controller.viewport.zoomToFit(TimelineSurface.Docked) }

                // Playback: the readout and the band follow the playhead.
                scrubTo(times[0])
                val before = readout()
                onUi { controller.togglePlayback() }
                delay(700)
                saveCrops("$theme-playing", settleFirst = false)
                val during = readout()
                delay(500)
                val later = readout()
                onUi { controller.togglePlayback() }
                settle()
                println("TIMELINE_CLOCK_READOUT $theme before=$before during=$during later=$later")
                assertNotEquals(before, during, "the readout moves while the deck plays")
                assertNotEquals(during, later, "the readout keeps moving while the deck plays")

                // Back to the first fixed time after playback: the same pixels as before it.
                scrubTo(times[0])
                saveCrops("$theme-after-playback")
            }
        } finally {
            studio.close()
        }
    }

    private suspend fun QaStudio.scrubTo(ms: Int) {
        onUi {
            controller.isScrubbingRuler = true
            controller.seekToMs(ms, allowCrossSlide = true, isTimelineScrub = true)
            controller.isScrubbingRuler = false
        }
        settle()
    }

    private fun QaStudio.readout(): String = onEdt {
        unmergedNode("ciacola-doc-timeline-playhead-readout")?.let(::textUnder).orEmpty()
    }

    private fun textUnder(node: SemanticsNode): String? =
        node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }
            ?: node.children.firstNotNullOfOrNull(::textUnder)

    /** Saves the transport bar and the header band, read from where they are in the window now. */
    private suspend fun QaStudio.saveCrops(name: String, settleFirst: Boolean = true) {
        val stage = automator.findOneByTestTag("ciacola-preview-viewport")?.boundsOnScreen
        if (stage != null) inputFor(window).mouseMove(stage.x + 4, stage.y + stage.height - 4)
        if (settleFirst) {
            delay(400)
            settle()
        }
        val image = screenshot(settleDelayMs = 0L)
        val dir = captureDir ?: return
        for ((part, tag) in listOf("transport" to "ciacola-doc-timeline-toolbar", "header" to "ciacola-timeline-header-band")) {
            val r: Rect = checkNotNull(onEdt { unmergedNode(tag)?.boundsInWindow }) { "$tag is in the window" }
            val left = r.left.roundToInt().coerceIn(0, image.width - 1)
            val top = r.top.roundToInt().coerceIn(0, image.height - 1)
            val right = r.right.roundToInt().coerceIn(left + 1, image.width)
            val bottom = r.bottom.roundToInt().coerceIn(top + 1, image.height)
            val file = File(dir, "$name-$part.png").also { it.parentFile.mkdirs() }
            ImageIO.write(image.getSubimage(left, top, right - left, bottom - top), "png", file)
            println("TIMELINE_CLOCK_EVIDENCE ${file.absolutePath}")
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun QaStudio.unmergedNode(tag: String): SemanticsNode? = onEdt {
        fun find(node: SemanticsNode): SemanticsNode? =
            if (node.config.getOrNull(SemanticsProperties.TestTag) == tag) node else node.children.firstNotNullOfOrNull(::find)
        window.semanticsOwners.firstNotNullOfOrNull { find(it.unmergedRootSemanticsNode) }
    }

    private fun <T> onEdt(block: () -> T): T {
        if (SwingUtilities.isEventDispatchThread()) return block()
        var result: Result<T>? = null
        SwingUtilities.invokeAndWait { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }
}
