package dev.sebastiano.ciacola.qa

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.studio.StudioMode
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Color
import java.awt.Rectangle
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.junit.Rule

/**
 * Evidence for Studio chrome motion (#507), in a real window on a small sample deck: frame
 * strips of the "add transition" `+` as the pointer arrives, and of the Present reveal bar as the
 * pointer touches the top edge. Each runs in the dark and the light theme, with Reduce motion off
 * and on. Reduce motion is injected into Studio; the system setting is never changed.
 *
 * Strips go to `CIACOLA_507_EVIDENCE_DIR` when set, else to the QA evidence directory; each path is
 * printed as `STUDIO_MOTION_EVIDENCE`.
 */
class StudioMotionSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun motionWithReduceMotionOff(): Unit = runSpectreTest(timeout = 240.seconds) { captureAll(reducedMotion = false) }

    @Test
    fun motionWithReduceMotionOn(): Unit = runSpectreTest(timeout = 240.seconds) { captureAll(reducedMotion = true) }

    private suspend fun captureAll(reducedMotion: Boolean) {
        for (preset in listOf(DeckThemePreset.StageDark, DeckThemePreset.KeynoteLight)) {
            val theme = if (preset == DeckThemePreset.StageDark) "dark" else "light"
            val motion = if (reducedMotion) "reduced" else "full"
            val studio = qa.launchStudio(
                preset = preset,
                documentFactory = { seamsFixture() to deckSpecimens { } },
                worker = "studio-motion-$theme-$motion",
                reducedMotion = reducedMotion,
                windowSize = DpSize(1000.dp, 700.dp),
            )
            try {
                with(studio) {
                    addTransitionStrip("add-transition-$theme-$motion")
                    revealBarStrip("reveal-bar-$theme-$motion")
                }
            } finally {
                studio.close()
            }
        }
    }

    private suspend fun QaStudio.addTransitionStrip(name: String) {
        openTimeline()
        onUi { controller.viewport.zoomToFit() }
        settle()
        val band = checkNotNull(automator.findOneByTestTag("ciacola-timeline-header-band")?.boundsOnScreen)
        val seam = controller.snapshot.transitionHeaders.firstNotNullOfOrNull { info ->
            if (info.transitionSpec.type != TransitionType.None && info.segmentMs > 0) return@firstNotNullOfOrNull null
            if (controller.currentPresentedSceneIndex in listOf(info.fromSceneIndex, info.toSceneIndex)) return@firstNotNullOfOrNull null
            automator.findOneByTestTag("ciacola-header-transition-${info.fromSlideId}-${info.toSlideId}")?.boundsOnScreen
        } ?: error("no empty transition seam: ${controller.snapshot.transitionHeaders}")
        automator.moveTo(checkNotNull(automator.findOneByTestTag("ciacola-doc-timeline-ruler")))
        delay(600)
        settle()
        val seamX = seam.x + seam.width / 2
        val region = Rectangle(seamX - 40, band.y, 80, band.height)
        val frames = frameStrip(region) { inputFor(window).mouseMove(seamX, seam.y + seam.height / 2) }
        save(name, frames, horizontal = true)
        automator.moveTo(checkNotNull(automator.findOneByTestTag("ciacola-doc-timeline-ruler")))
        delay(300)
    }

    private suspend fun QaStudio.revealBarStrip(name: String) {
        onUi { studioWorkspace.switchMode(StudioMode.Present) }
        delay(800)
        settle()
        val zone = checkNotNull(automator.findOneByTestTag("ciacola-present-reveal-zone")?.boundsOnScreen)
        val origin = runOnEdt { checkNotNull(findSkiaLayer(window)).locationOnScreen }
        inputFor(window).mouseMove(zone.x + zone.width / 2, zone.y + 200)
        delay(900)
        settle()
        val region = Rectangle(origin.x, origin.y, zone.width.coerceAtMost(720), 56)
        val frames = frameStrip(region) { inputFor(window).mouseMove(zone.x + zone.width / 2, zone.y + zone.height / 2) }
        save(name, frames, horizontal = false)
    }

    /** One crop of [region] before [start], then crops as fast as the window gives frames for 330 ms. */
    private suspend fun QaStudio.frameStrip(region: Rectangle, start: () -> Unit): List<Pair<Long, BufferedImage>> {
        val (origin, layerWidth) = runOnEdt {
            val layer = checkNotNull(findSkiaLayer(window))
            layer.locationOnScreen to layer.width
        }
        // Reads only the cropped pixels of each frame, so frames come every few milliseconds.
        fun cropOnEdt(): BufferedImage? {
            val layer = findSkiaLayer(window) ?: return null
            val bitmap = layer.screenshot() ?: return null
            try {
                val scale = bitmap.width.toDouble() / layerWidth
                val x = ((region.x - origin.x) * scale).toInt().coerceIn(0, bitmap.width - 1)
                val y = ((region.y - origin.y) * scale).toInt().coerceIn(0, bitmap.height - 1)
                val w = (region.width * scale).toInt().coerceIn(1, bitmap.width - x)
                val h = (region.height * scale).toInt().coerceIn(1, bitmap.height - y)
                val info = ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL)
                val bytes = bitmap.readPixels(info, w * 4, x, y) ?: return null
                val image = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
                for (i in 0 until w * h) {
                    val b = bytes[i * 4].toInt() and 0xFF
                    val g = bytes[i * 4 + 1].toInt() and 0xFF
                    val r = bytes[i * 4 + 2].toInt() and 0xFF
                    image.setRGB(i % w, i / w, (r shl 16) or (g shl 8) or b)
                }
                return image
            } finally {
                bitmap.close()
            }
        }
        val frames = mutableListOf(0L to checkNotNull(runOnEdt { cropOnEdt() }))
        start()
        val t0 = System.nanoTime()
        while (System.nanoTime() - t0 < 330_000_000L) {
            val shot = runOnEdt { cropOnEdt() }
            if (shot != null) frames += (System.nanoTime() - t0) / 1_000_000 to shot
            delay(16)
        }
        // The frame the motion settles on.
        delay(500)
        frames += -1L to checkNotNull(runOnEdt { cropOnEdt() })
        return frames
    }

    private fun QaStudio.save(name: String, frames: List<Pair<Long, BufferedImage>>, horizontal: Boolean) {
        val gap = 4
        val w = frames.maxOf { it.second.width }
        val h = frames.maxOf { it.second.height }
        val label = 16
        val strip = if (horizontal) {
            BufferedImage(frames.size * (w + gap), h + label, BufferedImage.TYPE_INT_RGB)
        } else {
            BufferedImage(w, frames.size * (h + label + gap), BufferedImage.TYPE_INT_RGB)
        }
        val g = strip.createGraphics()
        g.color = Color(128, 128, 128)
        g.fillRect(0, 0, strip.width, strip.height)
        frames.forEachIndexed { index, (ms, image) ->
            val x = if (horizontal) index * (w + gap) else 0
            val y = if (horizontal) 0 else index * (h + label + gap)
            g.color = Color.WHITE
            g.drawString(
                when {
                    index == 0 -> "rest"
                    ms < 0 -> "settled"
                    else -> "${ms}ms"
                },
                x + 2,
                y + 12,
            )
            g.drawImage(image, x, y + label, null)
        }
        g.dispose()
        val dir = System.getenv("CIACOLA_507_EVIDENCE_DIR")?.let(::File) ?: evidenceDir
        dir.mkdirs()
        val file = File(dir, "$name.png")
        ImageIO.write(strip, "png", file)
        println("STUDIO_MOTION_EVIDENCE ${file.absolutePath} frames=${frames.size}")
    }

    /** Three slides with no transitions, so every seam has an "add transition" `+`. */
    private fun seamsFixture(): DeckDocument = DeckDocument(
        id = "studio-motion-seams",
        title = "Motion Fixture",
        slides = listOf("Opening", "Middle", "Closing").mapIndexed { index, title ->
            SlideSpec(
                id = "m$index",
                title = title,
                transition = TransitionSpec(type = TransitionType.None),
                background = Fill.Solid("#111827"),
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "m$index-text",
                        frame = FrameSpec(x = 160.0, y = 300.0, w = 900.0, h = 140.0),
                        text = TextPayload(value = RichTextValue.Plain(title), size = 64.0, color = "foreground"),
                    ),
                ),
            )
        },
    )
}
