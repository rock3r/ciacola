package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Color
import java.awt.Font
import java.awt.Rectangle
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * Real-window check of the Design inspector's build step while the Timeline playhead is scrubbed
 * forward across the build steps of a slide. After every frame it reads the inspector's build step
 * and captures the window, cropped to the inspector.
 *
 * The step must move forward once per build step crossed, never back. The test prints the step
 * sequence (`SCRUB_BUILD_STEP`) and how often the inspector's pixels returned to the image of two
 * changes earlier (`flickers`). It saves the distinct inspector images in order as one strip, in
 * `CIACOLA_SCRUB_BEAT_EVIDENCE_DIR` when set, or in the QA evidence directory.
 */
class ScrubBuildStepSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun forwardScrubMovesTheInspectorBuildStepOncePerCrossingInStageDark() = scrubAcrossBuildSteps(DeckThemePreset.StageDark)

    @Test
    fun forwardScrubMovesTheInspectorBuildStepOncePerCrossingInKeynoteLight() = scrubAcrossBuildSteps(DeckThemePreset.KeynoteLight)

    private fun scrubAcrossBuildSteps(preset: DeckThemePreset): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(
            preset = preset,
            windowSize = DpSize(1440.dp, 920.dp),
            timelineDocked = true,
            timelineExpanded = true,
            deckId = "foundation",
            worker = "scrub-build-step",
        )
        with(studio) {
            openTimeline()
            val snapshot = controller.snapshot.snapshot
            // The first slide with at least two build steps.
            val scene = snapshot.eventBeats
                .filter { it.frameIndex > 0 }
                .groupBy { it.sceneIndex }
                .entries
                .first { it.value.size >= 2 }
                .key
            val crossings = snapshot.eventBeats.count { it.sceneIndex == scene && it.frameIndex > 0 }
            // Only the build steps: stop before the slide's exit boundary.
            val spans = snapshot.stateSpans.filter { it.sceneIndex == scene && !it.isBoundary }
            val startMs = spans.minOf { it.startMs }
            val endMs = spans.maxOf { it.startMs + it.durationMs } - 1
            restOnBeat(sceneIndex = scene, frameIndex = 0)
            settle()
            waitForWindowVisualIdle()

            val inspector = checkNotNull(automator.findOneByTestTag("ciacola-doc-element-inspector")?.boundsOnScreen) {
                "The Design inspector is not on screen"
            }
            val (origin, layerWidth) = runOnEdt {
                val layer = checkNotNull(findSkiaLayer(window)) { "no Compose surface in the window" }
                layer.locationOnScreen to layer.width
            }

            val steps = ArrayList<Int>()
            val frames = ArrayList<BufferedImage>()
            onUi {
                controller.isScrubbingRuler = true
                var ms = startMs
                while (ms < endMs) {
                    ms = (ms + STEP_MS).coerceAtMost(endMs)
                    controller.seekToMs(ms, isTimelineScrub = true)
                    withFrameNanos { }
                    steps += elementController.activeBeat
                    captureSkiaWindowFrameOnEdt(window)?.let { image ->
                        val scale = image.width.toDouble() / layerWidth
                        frames += image.crop(inspector, origin, scale)
                    }
                }
                controller.isScrubbingRuler = false
            }
            settle()

            val sequence = steps.distinctConsecutive()
            val changes = steps.zipWithNext().count { (a, b) -> a != b }
            // The distinct inspector images in order, and how often one came back after a change.
            val distinct = ArrayList<BufferedImage>()
            val distinctSteps = ArrayList<Int>()
            frames.forEachIndexed { i, image ->
                if (distinct.isEmpty() || !image.samePixels(distinct.last())) {
                    distinct += image
                    distinctSteps += steps[i]
                }
            }
            val flickers = (2 until distinct.size).count { distinct[it].samePixels(distinct[it - 2]) }
            val dir = System.getenv("CIACOLA_SCRUB_BEAT_EVIDENCE_DIR")?.let(::File) ?: evidenceDir
            dir.mkdirs()
            val strip = File(dir, "scrub-build-step-${preset.name}.png")
            ImageIO.write(strip(distinct, distinctSteps), "png", strip)
            println(
                "SCRUB_BUILD_STEP preset=${preset.name} frames=${steps.size} crossings=$crossings " +
                    "changes=$changes sequence=$sequence inspectorImages=${distinct.size} flickers=$flickers",
            )
            println("SCRUB_BUILD_STEP_EVIDENCE ${strip.absolutePath}")

            assertEquals((0..crossings).toList(), sequence, "Inspector build steps while scrubbing forward")
            assertEquals(0, flickers, "The inspector never shows an earlier image again while scrubbing forward")
        }
    }

    private fun List<Int>.distinctConsecutive(): List<Int> = filterIndexed { i, v -> i == 0 || this[i - 1] != v }

    private fun BufferedImage.crop(region: Rectangle, origin: java.awt.Point, scale: Double): BufferedImage {
        val x = ((region.x - origin.x) * scale).toInt().coerceIn(0, width - 1)
        val y = ((region.y - origin.y) * scale).toInt().coerceIn(0, height - 1)
        val w = (region.width * scale).toInt().coerceIn(1, width - x)
        val h = (region.height * scale).toInt().coerceIn(1, height - y)
        // A copy: the frame it comes from is not kept.
        return BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB).also { out ->
            val g = out.createGraphics()
            try {
                g.drawImage(getSubimage(x, y, w, h), 0, 0, null)
            } finally {
                g.dispose()
            }
        }
    }

    private fun BufferedImage.samePixels(other: BufferedImage): Boolean {
        if (width != other.width || height != other.height) return false
        return getRGB(0, 0, width, height, null, 0, width).contentEquals(
            other.getRGB(0, 0, width, height, null, 0, width),
        )
    }

    /** The images side by side, each labelled with its order and the inspector's build step. */
    private fun strip(images: List<BufferedImage>, steps: List<Int>): BufferedImage {
        val shown = images.take(MAX_STRIP_IMAGES)
        val label = 28
        val w = shown.sumOf { it.width } + GAP * (shown.size - 1).coerceAtLeast(0)
        val h = (shown.maxOfOrNull { it.height } ?: 1) + label
        return BufferedImage(w.coerceAtLeast(1), h, BufferedImage.TYPE_INT_ARGB).also { out ->
            val g = out.createGraphics()
            try {
                g.color = Color(0x80, 0x80, 0x80)
                g.fillRect(0, 0, out.width, out.height)
                g.font = Font(Font.SANS_SERIF, Font.BOLD, 18)
                var x = 0
                shown.forEachIndexed { i, image ->
                    g.color = Color.WHITE
                    g.drawString("#${i + 1}  step ${steps[i]}", x + 8, 20)
                    g.drawImage(image, x, label, null)
                    x += image.width + GAP
                }
            } finally {
                g.dispose()
            }
        }
    }

    private companion object {
        const val STEP_MS = 16
        const val GAP = 6
        const val MAX_STRIP_IMAGES = 16
    }
}
