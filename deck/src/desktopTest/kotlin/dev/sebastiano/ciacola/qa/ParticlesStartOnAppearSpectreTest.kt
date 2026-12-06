package dev.sebastiano.ciacola.qa

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.AdvanceDirection
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParticleEmitterSpec
import dev.sebastiano.ciacola.document.ParticlesPayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * Particle systems that enter on a build beat start empty and ramp up from the moment they
 * appear, while a pre-warmed one appears already full. Checked in a real Studio window by
 * counting lit pixels inside each node's frame, stepping forward, back and forward again.
 */
class ParticlesStartOnAppearSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun system(id: String, x: Double, preRollMs: Int) = NodeSpec(
        id = id,
        frame = FrameSpec(x = x, y = 240.0, w = 720.0, h = 600.0),
        particles = ParticlesPayload(
            seed = 7,
            lifespanMs = 4000,
            preRollMs = preRollMs,
            clip = true,
            emitters = listOf(
                ParticleEmitterSpec(
                    id = "e",
                    shape = "rect",
                    at = Vec2(360.0, 300.0),
                    w = 680.0,
                    h = 560.0,
                    rate = 150.0,
                    speed = 5.0,
                    size = 14.0,
                    colors = listOf("#FFFFFF"),
                ),
            ),
        ),
        builds = listOf(Build.Enter(beat = 1, effect = "appear", durationMs = 0)),
    )

    private val doc = DeckDocument(
        id = "particles-start-on-appear",
        title = "Particles start on appear",
        slides = listOf(
            SlideSpec(
                id = "s",
                title = "Particles",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(system("cold", 120.0, 0), system("warm", 1080.0, 3000)),
            ),
        ),
    )

    @Test
    fun aSystemThatEntersOnABuildBeatRampsUpAndAPreWarmedOneAppearsFull(): Unit =
        runSpectreTest(timeout = 120.seconds) {
            val captures = System.getenv("CIACOLA_SPECTRE_CAPTURE_DIR")?.takeIf { it.isNotBlank() }?.let(::File)
                ?: kotlin.io.path.createTempDirectory("ciacola-particles-appear-").toFile()
            val studio = qa.launchStudio(
                preset = DeckThemePreset.StageDark,
                windowSize = DpSize(1280.dp, 840.dp),
                timelineDocked = false,
                worker = "particles-appear",
                documentFactory = { doc to DeckSpecimenRegistry.Empty },
            )
            with(studio) {
                settle()
                // Rest on beat 0 a while: a slide-start clock would have filled the systems by now.
                delay(2500)

                // The arrow keys' own navigation call: a real animated step, not a jump. Returns the first
                // frame drawn after the step: the window keeps showing the last frame until the next one is
                // drawn, and an inactive window can take a few hundred milliseconds to draw it.
                suspend fun stepTo(beat: Int, direction: AdvanceDirection): BufferedImage {
                    val before = screenshot(settleDelayMs = 0L)
                    onUi { animatic.advance(direction) }
                    automator.waitUntil(description = "stepped to beat $beat", timeout = 5.seconds) {
                        animatic.presentedIndex == Storyboard.Index(0, beat)
                    }
                    val deadline = System.nanoTime() + 5.seconds.inWholeNanoseconds
                    while (System.nanoTime() < deadline) {
                        val current = screenshot(settleDelayMs = 0L)
                        if (differingFraction(before, current, channelTolerance = 2) > 0.0) return current
                        delay(10)
                    }
                    error("No frame of beat $beat was drawn within 5 s of the step")
                }

                fun litCounts(name: String, image: BufferedImage): Pair<Int, Int> {
                    ImageIO.write(image, "png", File(captures.apply { mkdirs() }, "$name.png"))
                    return lit(image, "cold") to lit(image, "warm")
                }

                val firstFrame = stepTo(1, AdvanceDirection.Forward)
                val (coldEarly, warmEarly) = litCounts("particles-appear-1-first-frames", firstFrame)
                delay(2000)
                val (coldLate, warmLate) = litCounts("particles-appear-2-after-2s", screenshot(settleDelayMs = 0L))
                println("particles-appear: cold $coldEarly -> $coldLate, warm $warmEarly -> $warmLate, captures in $captures")

                assertTrue(coldLate > 0, "the cold system emits after it appears")
                assertTrue(coldEarly * 3 < coldLate, "the cold system ramps up ($coldEarly then $coldLate lit pixels)")
                assertTrue(warmEarly * 2 > warmLate, "the pre-warmed system appears full ($warmEarly then $warmLate)")
                assertTrue(warmEarly > coldEarly * 3, "pre-warm shows more on the first frames ($warmEarly vs $coldEarly)")

                // Back and forward again: the cold system starts from empty again.
                stepTo(0, AdvanceDirection.Backward)
                // Beat 0 draws no particles: wait until it stops changing, so the next step's first frame is
                // told apart from the last frames of this one.
                waitForWindowVisualIdle()
                val againFrame = stepTo(1, AdvanceDirection.Forward)
                val (coldAgain, _) = litCounts("particles-appear-3-stepped-again", againFrame)
                assertTrue(coldAgain * 3 < coldLate, "stepping back and forward starts empty again ($coldAgain vs $coldLate)")
            }
        }

    /** Lit pixels inside node [id]'s on-screen frame in [image]. */
    private fun QaStudio.lit(image: BufferedImage, id: String): Int {
        val bounds = checkNotNull(automator.findOneByTestTag("doc-node-$id")?.boundsOnScreen) { "Missing doc-node-$id" }
        val scale = image.width.toDouble() / window.width.coerceAtLeast(1)
        val origin = window.locationOnScreen
        val x0 = ((bounds.x - origin.x) * scale).toInt().coerceIn(0, image.width - 1)
        val y0 = ((bounds.y - origin.y) * scale).toInt().coerceIn(0, image.height - 1)
        val x1 = ((bounds.x + bounds.width - origin.x) * scale).toInt().coerceIn(x0, image.width)
        val y1 = ((bounds.y + bounds.height - origin.y) * scale).toInt().coerceIn(y0, image.height)
        var count = 0
        for (y in y0 until y1) for (x in x0 until x1) {
            val argb = image.getRGB(x, y)
            val luma = 0.2126 * ((argb ushr 16) and 0xFF) + 0.7152 * ((argb ushr 8) and 0xFF) + 0.0722 * (argb and 0xFF)
            if (luma > 180) count++
        }
        return count
    }
}
