package dev.sebastiano.ciacola.qa

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MagicMoveNodeMotion
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParticleEmitterSpec
import dev.sebastiano.ciacola.document.ParticleFieldKinds
import dev.sebastiano.ciacola.document.ParticleFieldSpec
import dev.sebastiano.ciacola.document.ParticlesPayload
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.UnmatchedMotion
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.studio.StudioMode
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * An ambient particle field shown with its slide starts when a Magic Move starts bringing the slide
 * in, and drifts at real-time speed through the arrival and after it: never faster, never frozen.
 *
 * Checked in a real Studio window in Review mode with the Timeline docked. The test steps from the
 * first slide to the second and grabs the window as fast as it can. It then compares the mean
 * absolute difference between consecutive frames inside the field (grayscale, downscaled). The
 * field fades in during the arrival, so each frame is first scaled to the brightness of the next
 * one: what is left is motion. The check runs on the first arrival and again after stepping back
 * and forward.
 */
class ParticlesRunWhileArrivingSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private val field = NodeSpec(
        id = "field",
        frame = FrameSpec(x = 160.0, y = 140.0, w = 1600.0, h = 800.0),
        particles = ParticlesPayload(
            seed = 78,
            maxParticles = 220,
            lifespanMs = 9000,
            preRollMs = 2500,
            stillMs = 1000,
            clip = true,
            emitters = listOf(
                ParticleEmitterSpec(
                    id = "e",
                    shape = "rect",
                    at = Vec2(800.0, 400.0),
                    w = 1600.0,
                    h = 800.0,
                    rate = 20.0,
                    speed = 14.0,
                    size = 22.0,
                    colors = listOf("#FFFFFF"),
                ),
            ),
            fields = listOf(
                ParticleFieldSpec(id = "swirl", kind = ParticleFieldKinds.TURBULENCE, force = 18.0, scale = 260.0, evolution = 0.15),
            ),
        ),
        magicMove = MagicMoveNodeMotion(enter = UnmatchedMotion(effect = "dissolve")),
    )

    private fun box(x: Double) = NodeSpec(
        id = "box",
        frame = FrameSpec(x = x, y = 960.0, w = 160.0, h = 80.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FF00FF")),
    )

    private val doc = DeckDocument(
        id = "particles-hold-while-arriving",
        title = "Particles hold while arriving",
        slides = listOf(
            SlideSpec(
                id = "a",
                title = "Before",
                nodes = listOf(box(120.0)),
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = ARRIVAL_MS, curve = Curve.Linear),
            ),
            SlideSpec(id = "b", title = "Field", nodes = listOf(box(1640.0), field)),
        ),
    )

    @Test
    fun anAmbientFieldDriftsAtRealTimeSpeedWhileItsSlideArrives(): Unit = runSpectreTest(timeout = 120.seconds) {
        val captures = System.getenv("CIACOLA_SPECTRE_CAPTURE_DIR")?.takeIf { it.isNotBlank() }?.let(::File)
            ?: kotlin.io.path.createTempDirectory("ciacola-particles-arriving-").toFile()
        val studio = qa.launchStudio(
            preset = DeckThemePreset.StageDark,
            windowSize = DpSize(1280.dp, 900.dp),
            timelineDocked = true,
            initialMode = StudioMode.Review,
            worker = "particles-arriving",
            documentFactory = { doc to DeckSpecimenRegistry.Empty },
        )
        with(studio) {
            settle()
            delay(1500)

            /**
             * Steps to the second slide the way the stage's arrow key does, grabs every frame for a
             * while and returns the mean motion per millisecond during the arrival and after it.
             */
            suspend fun arrive(pass: String): Pair<Double, Double> {
                val frames = ArrayList<Pair<Long, BufferedImage>>()
                val start = System.nanoTime()
                onUi { controller.stepBeat(1) }
                while (System.nanoTime() - start < CAPTURE_NS) {
                    frames += (System.nanoTime() - start) / 1_000_000 to screenshot(settleDelayMs = 0L)
                    // Leave the UI thread room to draw the next frame.
                    delay(4)
                }
                automator.waitUntil(description = "on the second slide", timeout = 5.seconds) {
                    animatic.presentedIndex == Storyboard.Index(1, 0)
                }
                // The field covers most of the slide; Review mode may not tag stage nodes, so fall back to the stage.
                automator.refreshWindows()
                val bounds = checkNotNull(
                    (automator.findOneByTestTag("doc-node-field") ?: automator.findOneByTestTag("ciacola-review-stage"))?.boundsOnScreen,
                ) { "Missing the field and the stage" }
                val origin = window.locationOnScreen
                val grays = frames.map { (ms, image) ->
                    val scale = image.width.toDouble() / window.width.coerceAtLeast(1)
                    ms to grayscale(
                        image,
                        x0 = ((bounds.x - origin.x) * scale).toInt(),
                        y0 = ((bounds.y - origin.y) * scale).toInt(),
                        w = (bounds.width * scale).toInt(),
                        h = (bounds.height * scale).toInt(),
                    )
                }
                // Consecutive distinct frames only: a repeated grab of the same frame is no motion sample.
                val samples = grays.zipWithNext().filter { (a, b) -> !a.second.contentEquals(b.second) }
                    .map { (a, b) -> b.first to motion(a.second, b.second) / (b.first - a.first).coerceAtLeast(1) }
                File(captures.apply { mkdirs() }, "particles-arriving-$pass.csv")
                    .writeText("ms,motionPerMs\n" + samples.joinToString("\n") { "${it.first},${"%.5f".format(it.second)}" })
                listOf(ARRIVAL_MS / 4L, ARRIVAL_MS / 2L, ARRIVAL_MS + 600L).forEach { ms ->
                    frames.minByOrNull { abs(it.first - ms) }
                        ?.let { ImageIO.write(it.second, "png", File(captures, "particles-arriving-$pass-$ms.png")) }
                }
                // The arrival's frames, after the first few (the step's first frames can lag), and a stretch
                // well after it, when the field drifts at real-time speed.
                val arriving = samples.filter { it.first in 80L..(ARRIVAL_MS - 80L) }.map { it.second }
                val resting = samples.filter { it.first > ARRIVAL_MS + 400L }.map { it.second }
                println(
                    "particles-arriving $pass: ${frames.size} grabs, ${samples.size} distinct frames; motion per ms " +
                        "while arriving ${"%.5f".format(arriving.average())} (${arriving.size} frames), " +
                        "at rest ${"%.5f".format(resting.average())} (${resting.size} frames); captures in $captures",
                )
                assertTrue(arriving.size >= 5 && resting.size >= 5, "$pass: enough frames (${arriving.size} arriving, ${resting.size} at rest)")
                return arriving.average() to resting.average()
            }

            val first = arrive("first")
            // Back to the first slide (the arrival plays backward), and forward again.
            onUi { controller.stepBeat(-1) }
            automator.waitUntil(description = "back on the first slide", timeout = 5.seconds) {
                animatic.presentedIndex == Storyboard.Index(0, 0)
            }
            delay(1500)
            val again = arrive("again")
            for ((pass, motion) in listOf("first" to first, "again" to again)) {
                val (arriving, resting) = motion
                val ratio = arriving / resting
                assertTrue(
                    ratio in 0.4..2.5,
                    "$pass: the field drifts at the same speed while its slide arrives ($arriving per ms) as after it " +
                        "($resting per ms), ratio $ratio",
                )
            }
        }
    }

    /** A [w] by [h] region of [image] from ([x0], [y0]), averaged into 4x4 blocks of luma. */
    private fun grayscale(image: BufferedImage, x0: Int, y0: Int, w: Int, h: Int): DoubleArray {
        val cols = w / BLOCK
        val rows = h / BLOCK
        val out = DoubleArray(cols * rows)
        for (r in 0 until rows) for (c in 0 until cols) {
            var sum = 0.0
            for (dy in 0 until BLOCK) for (dx in 0 until BLOCK) {
                val x = (x0 + c * BLOCK + dx).coerceIn(0, image.width - 1)
                val y = (y0 + r * BLOCK + dy).coerceIn(0, image.height - 1)
                val argb = image.getRGB(x, y)
                sum += 0.2126 * ((argb ushr 16) and 0xFF) + 0.7152 * ((argb ushr 8) and 0xFF) + 0.0722 * (argb and 0xFF)
            }
            out[r * cols + c] = sum / (BLOCK * BLOCK)
        }
        return out
    }

    /**
     * Mean absolute difference between [a] and [b] after [a] is scaled to [b]'s brightness above the
     * background, so a uniform fade does not count as motion.
     */
    private fun motion(a: DoubleArray, b: DoubleArray): Double {
        val background = minOf(a.minOrNull() ?: 0.0, b.minOrNull() ?: 0.0)
        val sumA = a.sumOf { it - background }
        val sumB = b.sumOf { it - background }
        val gain = if (sumA > 1e-6) sumB / sumA else 1.0
        var total = 0.0
        for (i in a.indices) total += abs(background + (a[i] - background) * gain - b[i])
        return total / a.size.coerceAtLeast(1)
    }

    private companion object {
        const val ARRIVAL_MS = 680
        const val BLOCK = 4
        const val CAPTURE_NS = 2_400_000_000L
    }
}
