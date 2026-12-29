package dev.sebastiano.ciacola.replications.jewel

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertTrue

/** The flight of the confetti in `jewel.confettiPartyPopper`. */
@OptIn(ExperimentalTestApi::class)
class ConfettiPartyPopperMotionTest {
    private var loopMillis by mutableLongStateOf(0L)

    /** Follows the green piece, the last one of the burst. It flies to the right and never turns back. */
    @Test
    fun `a piece of confetti flies outwards without jumping back to the popper`() = runComposeUiTest {
        setContent {
            Box(Modifier.size(700.dp).background(Color(0xFF29223A)).testTag("stage")) {
                RenderJewelOrNjptSpecimen(
                    ref = "jewel.confettiPartyPopper",
                    loopMillis = loopMillis,
                    params = mapOf("mirrored" to false),
                    isInteractive = false,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        val flight = ArrayList<Pair<Long, Double>>()
        for (time in 0L..FADE_START_MS step 30L) {
            loopMillis = time
            waitForIdle()
            greenPieceX(onNodeWithTag("stage").captureToImage().toPixelMap())?.let { flight += time to it }
        }

        assertTrue(flight.size > 10, "The green piece must show for most of the burst, but it showed in ${flight.size} frames")
        for ((before, after) in flight.zipWithNext()) {
            assertTrue(
                after.second >= before.second - COVERED_PX,
                "The piece jumped back from x=${before.second} at ${before.first} ms to x=${after.second} at ${after.first} ms",
            )
        }
        assertTrue(flight.last().second - flight.first().second > 100, "The piece must fly away from the popper, but it went $flight")
    }

    /** The centre of the green piece, or `null` when the popper or a ribbon covers most of it. */
    private fun greenPieceX(pixels: PixelMap): Double? {
        var count = 0
        var sum = 0.0
        for (y in 0 until pixels.height step 2) {
            for (x in 0 until pixels.width step 2) {
                val color = pixels[x, y]
                // No other piece has more green than red and more red than blue, also when it is see-through.
                if (color.green > color.red + 0.1f && color.red > color.blue + 0.16f) {
                    count++
                    sum += x
                }
            }
        }
        return if (count >= 30) sum / count else null
    }

    private companion object {
        /** The pieces start to fade out just after this time, at 80% of the loop. */
        const val FADE_START_MS = 1_110L

        /** A ribbon over one side of the piece moves the centre of what shows, by less than this. */
        const val COVERED_PX = 30.0
    }
}
