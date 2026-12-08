package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.timeline.EffectPreviewRequest
import dev.sebastiano.ciacola.timeline.EffectPreviewSubject
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.awt.image.BufferedImage
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Glyph effects and `keyboard` on whole text, rendered for real. Before they were drawn by
 * character, `trackingBreathe`, `axisWave`, `auroraFill` and `scramble` drew nothing on a whole
 * text node (and `trackingBreathe` nothing by paragraph), `outlineDraw` only faded, and `keyboard`
 * showed the whole text at once.
 */
@OptIn(ExperimentalTestApi::class)
class WholeTextEffectsRenderTest {
    private val fontsDir = File("src/desktopMain/resources/fonts").takeIf { it.isDirectory }?.absolutePath

    private fun emphasis(effect: String, by: DeliveryBy = DeliveryBy.Whole) =
        EffectPreviewRequest(Build.Emphasis(beat = 1, effect = effect, by = by), EffectPreviewSubject.Text("Make it move"), 2000, 0f)

    private fun enter(effect: String) =
        EffectPreviewRequest(Build.Enter(beat = 1, effect = effect), EffectPreviewSubject.Text("Make it move"), 2000, 0f)

    /** Renders every request in [requests] at each of its fractions, in order. */
    private fun render(requests: List<EffectPreviewRequest>): List<BufferedImage> {
        val frames = mutableListOf<BufferedImage>()
        runComposeUiTest {
            val renderer = StudioEffectPreviewRenderer().also { it.config = EffectPreviewDocuments.config(fontsDir) }
            var current: EffectPreviewRequest? by mutableStateOf(null)
            setContent {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(480.dp, 270.dp).testTag(TAG)) {
                        current?.let { renderer.Preview(it, playing = false, modifier = Modifier.size(480.dp, 270.dp)) }
                    }
                }
            }
            for (request in requests) {
                current = request
                waitForIdle()
                mainClock.advanceTimeBy(64)
                waitForIdle()
                frames += onNodeWithTag(TAG).captureToImage().toAwtImage()
            }
        }
        return frames
    }

    @Test
    fun `glyph emphases move whole text`() {
        val cases = listOf("trackingBreathe", "axisWave", "auroraFill", "scramble").associateWith { emphasis(it) } +
            // A one-line paragraph is a single piece: tracking by paragraph used to move nothing.
            ("trackingBreathe by paragraph" to emphasis("trackingBreathe", DeliveryBy.Paragraph))
        val still = mutableMapOf<String, Double>()
        for ((name, request) in cases) {
            // The emphasis starts and ends on the resting text; in between it must differ from it.
            val (rest, a, b) = render(listOf(0f, 0.3f, 0.5f).map { request.copy(stillFraction = it) })
            val moved = maxOf(meanDistance(rest, a), meanDistance(rest, b))
            println("  $name differs from rest by %.2f".format(moved))
            if (moved < MIN_DIFFERENCE) still[name] = moved
        }
        assertTrue(still.isEmpty(), "whole-text emphases that do not move: $still")
    }

    @Test
    fun `outline draw on whole text traces instead of fading`() {
        val outline = enter("outlineDraw")
        val fade = outline.copy(build = (outline.build as Build.Enter).copy(effect = "dissolve"))
        val frames = render(listOf(outline, fade).map { it.copy(stillFraction = 0.3f) })
        val difference = meanDistance(frames[0], frames[1])
        println("  outlineDraw differs from a dissolve by %.2f".format(difference))
        assertTrue(difference >= MIN_DIFFERENCE, "outlineDraw on whole text looks like a dissolve ($difference)")
    }

    @Test
    fun `keyboard on whole text types it character by character`() {
        val (start, mid, end) = render(listOf(0.02f, 0.5f, 1f).map { enter("keyboard").copy(stillFraction = it) })
        val fromStart = meanDistance(mid, start)
        val fromEnd = meanDistance(mid, end)
        println("  keyboard half way differs from start by %.2f and from end by %.2f".format(fromStart, fromEnd))
        assertTrue(fromStart >= MIN_DIFFERENCE && fromEnd >= MIN_DIFFERENCE, "keyboard half way looks like its start or end")
    }

    private fun meanDistance(a: BufferedImage, b: BufferedImage): Double {
        var sum = 0L
        for (y in 0 until a.height) for (x in 0 until a.width) {
            val p = a.getRGB(x, y)
            val q = b.getRGB(x, y)
            sum += abs(((p shr 16) and 0xFF) - ((q shr 16) and 0xFF)) +
                abs(((p shr 8) and 0xFF) - ((q shr 8) and 0xFF)) +
                abs((p and 0xFF) - (q and 0xFF))
        }
        return sum.toDouble() / (a.width * a.height)
    }

    private companion object {
        const val TAG = "whole-text-effects"

        /** Mean colour distance below which two frames look the same. */
        const val MIN_DIFFERENCE = 0.5
    }
}
