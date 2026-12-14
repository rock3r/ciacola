package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.snapshots.Snapshot
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.qa.findSkiaLayer
import dev.sebastiano.ciacola.qa.runOnEdt
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Color
import java.awt.Rectangle
import java.awt.event.InputEvent
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.junit.Rule

/**
 * Real-window check of #506 on the sample deck: a click on Fit or on the zoom-in button animates the
 * Timeline zoom with `StudioMotion.Layout`, and snaps with Reduce motion on. Dark runs with Reduce
 * motion off, light with it on; Reduce motion is injected into Studio, the system setting is never
 * changed. Each click saves a frame strip of the header band and ruler and prints the time of every
 * zoom frame as `TIMELINE_MOTION_FRAMES`.
 */
class TimelineViewportMotionSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun fitAndZoomInAnimateInTheDarkThemeWithReduceMotionOff(): Unit =
        runSpectreTest(timeout = 180.seconds) { capture(DeckThemePreset.StageDark, "dark", reducedMotion = false) }

    @Test
    fun fitAndZoomInSnapInTheLightThemeWithReduceMotionOn(): Unit =
        runSpectreTest(timeout = 180.seconds) { capture(DeckThemePreset.KeynoteLight, "light", reducedMotion = true) }

    private suspend fun capture(preset: DeckThemePreset, theme: String, reducedMotion: Boolean) {
        val studio = qa.launchStudio(
            preset = preset,
            deckId = "foundation",
            timelineDocked = true,
            timelineExpanded = true,
            reducedMotion = reducedMotion,
            worker = "timeline-motion-$theme",
        )
        try {
            with(studio) {
                openTimeline()
                onUi { controller.setTrackFilter(TimelineTrackFilterMode.AllSlides) }
                settle()
                val name = "$theme-${if (reducedMotion) "reduced" else "full"}"

                // Fit, from a zoomed-in view of the first six seconds.
                clickAndRecord("fit-$name", "ciacola-doc-timeline-fit-all", reducedMotion) {
                    controller.viewport.zoomToRange(0, 6_000, surface = TimelineSurface.Docked)
                }
                assertEquals(
                    controller.viewport.fitDpPerMs(TimelineSurface.Docked),
                    controller.viewport.dpPerMs,
                    1e-6f,
                    "Fit did not end at the fit zoom",
                )

                // Zoom in once from the fit.
                val beforeZoomIn = controller.viewport.dpPerMs
                clickAndRecord("zoom-in-$name", "ciacola-doc-timeline-zoom-in", reducedMotion) {
                    controller.viewport.zoomToFit(TimelineSurface.Docked)
                }
                assertEquals(beforeZoomIn * 1.4f, controller.viewport.dpPerMs, beforeZoomIn * 1e-4f, "Zoom in did not end at 1.4x")
            }
        } finally {
            studio.close()
        }
    }

    /**
     * Clicks [tag] twice from the same [setup]. The first click only times the zoom frames, so
     * nothing else runs on the UI thread. The second click saves a frame strip of the header band
     * and ruler. Then it checks that the move animated, or snapped with Reduce motion on.
     */
    private suspend fun QaStudio.clickAndRecord(name: String, tag: String, reducedMotion: Boolean, setup: () -> Unit) {
        val band = checkNotNull(automator.findOneByTestTag("ciacola-timeline-header-band")?.boundsOnScreen)
        val ruler = checkNotNull(automator.findOneByTestTag("ciacola-doc-timeline-ruler")?.boundsOnScreen)
        val region = band.union(ruler)
        val button = automator.waitForNode(tag = tag, timeout = 5.seconds).centerOnScreen
        val input = inputFor(window)

        suspend fun prepare(): Float {
            onUi { setup() }
            settle()
            waitForWindowVisualIdle()
            input.mouseMove(button.x, button.y)
            delay(150)
            return controller.viewport.dpPerMs
        }

        fun release(): Long {
            input.mousePress(InputEvent.BUTTON1_DOWN_MASK)
            Thread.sleep(16)
            val t0 = System.nanoTime()
            input.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
            return t0
        }

        // Pass 1: the time of every drawn zoom frame. Each applied snapshot change that moved the
        // zoom is one frame.
        val startDp = prepare()
        val zoomFrames = mutableListOf<Pair<Long, Float>>()
        var t0 = 0L
        var lastDp = startDp
        val observer = Snapshot.registerApplyObserver { _, _ ->
            val dp = controller.viewport.dpPerMs
            if (t0 != 0L && dp != lastDp) {
                zoomFrames += (System.nanoTime() - t0) / 1_000_000 to dp
                lastDp = dp
            }
        }
        try {
            t0 = release()
            delay(450)
            settle()
        } finally {
            observer.dispose()
        }
        val endDp = controller.viewport.dpPerMs

        // Pass 2: the frame strip, from the same start.
        prepare()
        val raw = mutableListOf("rest" to checkNotNull(runOnEdt { grab(region) }))
        val stripT0 = release()
        while (System.nanoTime() - stripT0 < 330_000_000L) {
            runOnEdt { grab(region) }?.let { raw += "${(System.nanoTime() - stripT0) / 1_000_000}ms" to it }
            delay(8)
        }
        settle()
        raw += "settled" to checkNotNull(runOnEdt { grab(region) })
        save(name, raw.map { (label, grab) -> label to grab.toImage() })

        val gaps = zoomFrames.zipWithNext { a, b -> b.first - a.first }
        println(
            "TIMELINE_MOTION_FRAMES $name reduced=$reducedMotion start=$startDp end=$endDp " +
                "frames=${zoomFrames.size} times=${zoomFrames.map { it.first }} gapsMs=$gaps " +
                "lastFrameMs=${zoomFrames.lastOrNull()?.first}",
        )
        val between = zoomFrames.count { (_, dp) -> abs(dp - startDp) > 1e-7f && abs(dp - endDp) > 1e-7f }
        if (reducedMotion) {
            assertEquals(0, between, "With Reduce motion on, $name must snap: $zoomFrames")
        } else {
            assertTrue(between >= 5, "With Reduce motion off, $name must draw in-between frames: $zoomFrames")
            val first = zoomFrames.first().first
            val last = zoomFrames.last().first
            assertTrue(last - first in 150L..300L, "$name should last about 200 ms, ran from $first to $last ms")
        }
    }

    /** The raw pixels of [region] in the window's current frame, read on the UI thread. */
    private class Grab(val width: Int, val height: Int, val bytes: ByteArray) {
        fun toImage(): BufferedImage {
            val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
            for (i in 0 until width * height) {
                val b = bytes[i * 4].toInt() and 0xFF
                val g = bytes[i * 4 + 1].toInt() and 0xFF
                val r = bytes[i * 4 + 2].toInt() and 0xFF
                image.setRGB(i % width, i / width, (r shl 16) or (g shl 8) or b)
            }
            return image
        }
    }

    private fun QaStudio.grab(region: Rectangle): Grab? {
        val layer = findSkiaLayer(window) ?: return null
        val origin = layer.locationOnScreen
        val bitmap = layer.screenshot() ?: return null
        try {
            val scale = bitmap.width.toDouble() / layer.width
            val x = ((region.x - origin.x) * scale).toInt().coerceIn(0, bitmap.width - 1)
            val y = ((region.y - origin.y) * scale).toInt().coerceIn(0, bitmap.height - 1)
            val w = (region.width * scale).toInt().coerceIn(1, bitmap.width - x)
            val h = (region.height * scale).toInt().coerceIn(1, bitmap.height - y)
            val bytes = bitmap.readPixels(ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL), w * 4, x, y) ?: return null
            return Grab(w, h, bytes)
        } finally {
            bitmap.close()
        }
    }

    private fun QaStudio.save(name: String, frames: List<Pair<String, BufferedImage>>) {
        val gap = 4
        val label = 18
        val w = frames.maxOf { it.second.width }
        val h = frames.maxOf { it.second.height }
        val strip = BufferedImage(w, frames.size * (h + label + gap), BufferedImage.TYPE_INT_RGB)
        val g = strip.createGraphics()
        g.color = Color(128, 128, 128)
        g.fillRect(0, 0, strip.width, strip.height)
        frames.forEachIndexed { index, (text, image) ->
            val y = index * (h + label + gap)
            g.color = Color.WHITE
            g.drawString(text, 4, y + 13)
            g.drawImage(image, 0, y + label, null)
        }
        g.dispose()
        val file = File(evidenceDir, "timeline-motion-$name.png").also { it.parentFile.mkdirs() }
        ImageIO.write(strip, "png", file)
        println("TIMELINE_MOTION_EVIDENCE ${file.absolutePath} frames=${frames.size}")
    }
}
