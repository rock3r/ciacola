package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Point
import java.awt.Rectangle
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * Real-window check of the two layout-change cues (#514), in the dark and the light theme, on the
 * foundation sample deck:
 *
 * - A click on a build step in the timeline switches the inspector from Design to Animate. A soft
 *   highlight shows on the Animate tab for a moment, then goes away.
 * - Add Build Step and Undo re-plan the timeline. A soft highlight shows on the build steps that
 *   changed, then goes away.
 *
 * Each check compares the region during the cue with the same region after it. Bounds are read
 * just before each screenshot, because the system can move the test window.
 */
class LayoutChangeCuesSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun timelineClickAndReplanShowAShortCueInBothThemes(): Unit = runSpectreTest(timeout = 240.seconds) {
        val studio = qa.launchStudio(
            preset = DeckThemePreset.StageDark,
            windowSize = DpSize(1360.dp, 900.dp),
            deckId = "foundation",
            timelineDocked = true,
            timelineExpanded = true,
            worker = "layout-change-cues",
        )
        // Every check runs in both themes before the test fails, so one run shows all of them.
        val problems = mutableListOf<String>()
        fun expect(ok: Boolean, message: String) {
            if (!ok) problems += message
        }
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            waitForWindowVisualIdle()
            for ((preset, label) in listOf(DeckThemePreset.StageDark to "dark", DeckThemePreset.KeynoteLight to "light")) {
                setThemePreset(preset)
                waitForWindowVisualIdle()

                // 1. A click on a build step in the timeline switches Design to Animate.
                onUi { studioWorkspace.activeTab = StudioInspectorTab.Design }
                settle()
                waitForWindowVisualIdle()
                val beat = onUi { controller.snapshot.beatHeaders.first { it.sceneIndex == 0 } }
                automator.click(automator.waitForNode(tag = "ciacola-header-beat-${beat.slideId}-${beat.beatIndex}", timeout = 5.seconds))
                delay(CUE_PEAK_MS)
                val tabDuring = crop(TAB_ROW_TAG, focusTag = TAB_TAG)
                delay(CUE_GONE_MS)
                val tabAfterCrop = crop(TAB_ROW_TAG, focusTag = TAB_TAG)
                delay(300)
                val tabLater = crop(TAB_TAG)
                save("tab-swap-$label-during", tabDuring.whole)
                save("tab-swap-$label-after", tabAfterCrop.whole)
                val tabAfter = tabAfterCrop.focus
                expect(onUi { studioWorkspace.activeTab } == StudioInspectorTab.Animate, "the timeline click opens Animate in the $label theme")
                val tabCue = changedShare(tabDuring.focus, tabAfter)
                println("LAYOUT_CUE $label tab cue=${"%.3f".format(tabCue)} settled=${"%.3f".format(changedShare(tabAfter, tabLater))}")
                expect(tabCue > MIN_CUE_SHARE, "the Animate tab shows a cue after the timeline click in the $label theme ($tabCue)")
                expect(changedShare(tabAfter, tabLater) < MAX_SETTLED_SHARE, "the tab cue is gone in the $label theme")

                // 2. Add Build Step re-plans the slide: the new step shows a cue.
                restOnBeat(sceneIndex = 0, frameIndex = 0)
                waitForWindowVisualIdle()
                assertTrue(onUi { studioWorkspace.addBuildStep() }, "Add Build Step runs")
                val added = onUi { controller.snapshot.beatHeaders.filter { it.sceneIndex == 0 }.maxBy { it.beatIndex } }
                val addedTag = "ciacola-header-beat-${added.slideId}-${added.beatIndex}"
                delay(CUE_PEAK_MS)
                val stepDuring = crop(BAND_TAG, focusTag = addedTag)
                delay(CUE_GONE_MS)
                val stepAfter = crop(BAND_TAG, focusTag = addedTag)
                save("add-step-$label-during", stepDuring.whole)
                save("add-step-$label-after", stepAfter.whole)
                val stepCue = changedShare(stepDuring.focus, stepAfter.focus)
                println("LAYOUT_CUE $label add-step cue=${"%.3f".format(stepCue)}")
                expect(stepCue > MIN_CUE_SHARE, "the new build step shows a cue in the $label theme ($stepCue)")

                // 3. Undo re-plans it back: the slide whose steps changed shows a cue.
                assertTrue(onUi { studioWorkspace.undo() }, "Undo runs")
                val firstTag = "ciacola-header-beat-${beat.slideId}-0"
                delay(CUE_PEAK_MS)
                val undoDuring = crop(BAND_TAG, focusTag = firstTag)
                delay(CUE_GONE_MS)
                val undoAfter = crop(BAND_TAG, focusTag = firstTag)
                save("undo-step-$label-during", undoDuring.whole)
                save("undo-step-$label-after", undoAfter.whole)
                val undoCue = changedShare(undoDuring.focus, undoAfter.focus)
                println("LAYOUT_CUE $label undo cue=${"%.3f".format(undoCue)}")
                expect(undoCue > MIN_CUE_SHARE, "the slide shows a cue after Undo in the $label theme ($undoCue)")
            }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }

    @Test
    fun withReduceMotionTheTabCueShowsStillAndThenGoes(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(
            preset = DeckThemePreset.StageDark,
            windowSize = DpSize(1360.dp, 900.dp),
            deckId = "foundation",
            timelineDocked = true,
            timelineExpanded = true,
            reducedMotion = true,
            worker = "layout-change-cues-reduced",
        )
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            onUi { studioWorkspace.activeTab = StudioInspectorTab.Design }
            settle()
            waitForWindowVisualIdle()
            val beat = onUi { controller.snapshot.beatHeaders.first { it.sceneIndex == 0 } }
            automator.click(automator.waitForNode(tag = "ciacola-header-beat-${beat.slideId}-${beat.beatIndex}", timeout = 5.seconds))
            // The cue's strength in every frame for well over the hold time.
            val strengths = onUi {
                val cue = studioWorkspace.inspectorTabCue
                val start = withFrameMillis { it }
                buildList {
                    while (withFrameMillis { it } - start < CUE_GONE_MS) add(cue.alpha)
                }
            }
            println("LAYOUT_CUE reduced strengths=${strengths.distinct()} frames=${strengths.size}")
            assertEquals(StudioInspectorTab.Animate, onUi { studioWorkspace.activeTab })
            assertTrue(1f in strengths, "the cue shows with Reduce motion on")
            assertTrue(strengths.all { it == 0f || it == 1f }, "the cue never fades with Reduce motion on: ${strengths.distinct()}")
            assertEquals(0f, strengths.last(), "the cue is gone after the hold")
            save("tab-swap-dark-reduced-after", crop(TAB_ROW_TAG))
        }
    }

    private class RegionCrop(val whole: BufferedImage, val focus: BufferedImage)

    /** A crop of the node tagged [tag] from a fresh window image, with bounds read now. */
    private suspend fun QaStudio.crop(tag: String): BufferedImage {
        val (image, origin, scale) = windowImage()
        return image.cropTo(bounds(tag), origin, scale)
    }

    /** The node tagged [tag], and the part of it under the node tagged [focusTag], from one window image. */
    private suspend fun QaStudio.crop(tag: String, focusTag: String): RegionCrop {
        val band = bounds(tag)
        val focus = bounds(focusTag).intersection(band)
        val (image, origin, scale) = windowImage()
        return RegionCrop(image.cropTo(band, origin, scale), image.cropTo(focus, origin, scale))
    }

    private fun bounds(tag: String): Rectangle = checkNotNull(qa.automator.findOneByTestTag(tag)?.boundsOnScreen) { "no $tag" }

    /** The window image and, read at the same moment, its origin on screen and the scale from points to pixels. */
    private suspend fun QaStudio.windowImage(): Triple<BufferedImage, Point, Double> {
        val image = screenshot(window, settleDelayMs = 0L)
        val (origin, width) = runOnEdt {
            val layer = checkNotNull(findSkiaLayer(window)) { "no Compose surface in the window" }
            layer.locationOnScreen to layer.width
        }
        return Triple(image, origin, image.width.toDouble() / width)
    }

    private fun BufferedImage.cropTo(region: Rectangle, origin: Point, scale: Double): BufferedImage {
        val x = ((region.x - origin.x) * scale).toInt().coerceIn(0, width - 1)
        val y = ((region.y - origin.y) * scale).toInt().coerceIn(0, height - 1)
        val w = (region.width * scale).toInt().coerceIn(1, width - x)
        val h = (region.height * scale).toInt().coerceIn(1, height - y)
        val copy = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        copy.graphics.drawImage(getSubimage(x, y, w, h), 0, 0, null)
        return copy
    }

    /** The share of pixels whose colour differs by more than a small tolerance between [a] and [b]. */
    private fun changedShare(a: BufferedImage, b: BufferedImage): Double {
        val w = minOf(a.width, b.width)
        val h = minOf(a.height, b.height)
        if (w == 0 || h == 0) return 0.0
        var changed = 0
        for (y in 0 until h) {
            for (x in 0 until w) {
                val p = a.getRGB(x, y)
                val q = b.getRGB(x, y)
                var worst = 0
                for (shift in intArrayOf(0, 8, 16)) worst = max(worst, abs(((p shr shift) and 0xFF) - ((q shr shift) and 0xFF)))
                if (worst > PIXEL_TOLERANCE) changed++
            }
        }
        return changed.toDouble() / (w * h)
    }

    private fun save(name: String, image: BufferedImage) {
        val dir = System.getenv("CIACOLA_514_EVIDENCE_DIR")?.let(::File) ?: return
        dir.mkdirs()
        ImageIO.write(image, "png", File(dir, "$name.png"))
    }

    private companion object {
        const val TAB_TAG = "ciacola-studio-tab-animate"
        const val TAB_ROW_TAG = "ciacola-studio-tab-row"
        const val BAND_TAG = "ciacola-timeline-header-band"

        /** Inside the cue's full-strength hold, after its fade in. */
        const val CUE_PEAK_MS = 300L

        /** From the peak sample to well after the cue's fade out. */
        const val CUE_GONE_MS = 1_200L
        const val PIXEL_TOLERANCE = 10
        const val MIN_CUE_SHARE = 0.3
        const val MAX_SETTLED_SHARE = 0.02
    }
}
