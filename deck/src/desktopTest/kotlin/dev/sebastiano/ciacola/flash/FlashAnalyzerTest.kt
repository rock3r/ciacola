package dev.sebastiano.ciacola.flash

import kotlin.math.PI
import kotlin.math.cos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Uses a grid of 12 x 12 cells, so the visual field is 4 x 4 cells and more than 4 of them must flash. */
class FlashAnalyzerTest {
    private val fps = 100

    private fun gray(value: Float) = floatArrayOf(value, value, value)

    private val black = gray(0f)
    private val white = gray(1f)

    /** Plays [frameCount] frames. [color] gives the linear color of a cell in a frame. */
    private fun play(frameCount: Int, color: (frame: Int, x: Int, y: Int) -> FloatArray): List<FlashViolation> {
        val analyzer = FlashAnalyzer(columns = 12, rows = 12)
        val cells = FloatArray(12 * 12 * 3)
        for (frame in 0 until frameCount) {
            for (y in 0 until 12) for (x in 0 until 12) color(frame, x, y).copyInto(cells, (y * 12 + x) * 3)
            analyzer.addFrame(frame * 1_000_000_000L / fps, cells)
        }
        return analyzer.violations()
    }

    /** [off], then [flashes] times [on] and [off] again, each for [half] frames, from frame [start]. */
    private fun blink(frame: Int, flashes: Int, off: FloatArray, on: FloatArray, start: Int = 10, half: Int = 10): FloatArray {
        val part = if (frame < start) -1 else (frame - start) / half
        return if (part in 0 until flashes * 2 && part % 2 == 0) on else off
    }

    @Test
    fun `three flashes in a second pass and four do not`() {
        assertEquals(emptyList(), play(300) { frame, _, _ -> blink(frame, 3, black, white) })

        val violation = play(300) { frame, _, _ -> blink(frame, 4, black, white) }.single()
        assertEquals(FlashKind.General, violation.kind)
        assertEquals(4, violation.flashesInWorstSecond)
        assertEquals(100_000_000L, violation.startNanos)
        assertEquals(800_000_000L, violation.endNanos)
        assertEquals(FlashRegion(0f, 0f, 1f, 1f), violation.region)
    }

    @Test
    fun `three flashes in every second pass for as long as they last`() {
        // A change every 17 frames is a little less than three flashes in each second.
        assertEquals(emptyList(), play(1_000) { frame, _, _ -> blink(frame, 25, black, white, half = 17) })
    }

    @Test
    fun `flashes over the border of two seconds count together`() {
        val violation = play(300) { frame, _, _ -> blink(frame, 4, black, white, start = 60) }.single()
        assertEquals(600_000_000L, violation.startNanos)
        assertEquals(1_300_000_000L, violation.endNanos)
    }

    @Test
    fun `flashes far apart in time are two violations`() {
        val violations = play(600) { frame, _, _ ->
            if (frame < 300) blink(frame, 4, black, white) else blink(frame - 300, 5, black, white)
        }
        assertEquals(listOf(4, 5), violations.map { it.flashesInWorstSecond })
        assertEquals(listOf(100_000_000L, 3_100_000_000L), violations.map { it.startNanos })
    }

    @Test
    fun `an area of a quarter of the visual field passes and a larger one does not`() {
        fun playPatch(width: Int, height: Int) = play(200) { frame, x, y ->
            if (x in 6 until 6 + width && y in 3 until 3 + height) blink(frame, 6, black, white) else black
        }
        assertEquals(emptyList(), playPatch(2, 2))

        val region = playPatch(3, 2).single().region
        assertEquals(FlashRegion(6 / 12f, 3 / 12f, 9 / 12f, 5 / 12f), region)
    }

    @Test
    fun `small areas far from each other pass`() {
        val violations = play(200) { frame, x, y ->
            val isPatch = (x < 2 || x >= 10) && (y < 2 || y >= 10)
            if (isPatch) blink(frame, 6, black, white) else black
        }
        assertEquals(emptyList(), violations)
    }

    @Test
    fun `slow fades pass`() {
        // One full fade up and down every two seconds.
        val violations = play(1_000) { frame, _, _ -> gray((0.5 - 0.5 * cos(PI * frame / fps)).toFloat()) }
        assertEquals(emptyList(), violations)
    }

    @Test
    fun `a ramp of many small steps up and down is one flash`() {
        // 0 to 0.8 and back in 20 frames: each step is 0.08, which alone is too small to count.
        fun ramps(count: Int) = play(300) { frame, _, _ ->
            val step = frame % 20
            if (frame >= count * 20) black else gray(0.08f * (if (step <= 10) step else 20 - step))
        }
        assertEquals(emptyList(), ramps(3))
        assertEquals(4, ramps(4).single().flashesInWorstSecond)
    }

    @Test
    fun `changes under a tenth pass`() {
        assertEquals(emptyList(), play(200) { frame, _, _ -> blink(frame, 8, gray(0.3f), gray(0.39f)) })
        assertEquals(1, play(200) { frame, _, _ -> blink(frame, 8, gray(0.3f), gray(0.41f)) }.size)
    }

    @Test
    fun `flashes between bright pictures pass`() {
        assertEquals(emptyList(), play(200) { frame, _, _ -> blink(frame, 8, gray(0.8f), white) })
        assertEquals(1, play(200) { frame, _, _ -> blink(frame, 8, gray(0.78f), white) }.size)
    }

    private val red = floatArrayOf(1f, 0f, 0f)

    @Test
    fun `saturated red at the same luminance is a red flash`() {
        val violation = play(200) { frame, _, _ -> blink(frame, 4, gray(0.2126f), red) }.single()
        assertEquals(FlashKind.Red, violation.kind)
        assertEquals(4, violation.flashesInWorstSecond)
        assertEquals(emptyList(), play(200) { frame, _, _ -> blink(frame, 3, gray(0.2126f), red) })
    }

    @Test
    fun `a red that is not saturated is not a red flash`() {
        // R / (R + G + B) is 0.71, and the luminance is the same as the gray.
        val softRed = floatArrayOf(0.5f, 0.1f, 0.1f)
        val gray = gray(0.2126f * 0.5f + (0.7152f + 0.0722f) * 0.1f)
        assertEquals(emptyList(), play(200) { frame, _, _ -> blink(frame, 8, gray, softRed) })
    }

    @Test
    fun `a saturated red that is close to the other color is not a red flash`() {
        // Both sides are saturated reds.
        val otherRed = floatArrayOf(0.8f, 0.15f, 0.05f)
        assertEquals(emptyList(), play(200) { frame, _, _ -> blink(frame, 8, red, otherRed) })
        // R / (R + G + B) is 0.82, but this red is only about 0.16 from gray in the diagram.
        val paleRed = floatArrayOf(0.82f, 0.09f, 0.09f)
        val gray = gray(0.2126f * 0.82f + (0.7152f + 0.0722f) * 0.09f)
        assertEquals(emptyList(), play(200) { frame, _, _ -> blink(frame, 8, gray, paleRed) })
    }

    @Test
    fun `red and black are a red flash, also when the red is too dark for a general one`() {
        val bright = play(200) { frame, _, _ -> blink(frame, 4, black, red) }
        assertEquals(setOf(FlashKind.General, FlashKind.Red), bright.map { it.kind }.toSet())

        val dark = play(200) { frame, _, _ -> blink(frame, 4, black, floatArrayOf(0.3f, 0f, 0f)) }.single()
        assertEquals(FlashKind.Red, dark.kind)
        assertEquals(4, dark.flashesInWorstSecond)
    }

    @Test
    fun `noise in a nearly black picture is quiet`() {
        val noise = listOf(
            floatArrayOf(0.004f, 0f, 0f),
            floatArrayOf(0f, 0f, 0.004f),
            floatArrayOf(0.06f, 0f, 0f),
            floatArrayOf(0f, 0.004f, 0f),
            floatArrayOf(0.019f, 0f, 0f),
            floatArrayOf(0.021f, 0f, 0f),
            black,
        )
        assertEquals(emptyList(), play(300) { frame, x, y -> noise[(frame + x + y) % noise.size] })
    }

    @Test
    fun `a slow ramp to red and back is one red flash`() {
        // From gray to red in 10 small steps and back, at the same luminance.
        fun ramps(count: Int) = play(300) { frame, _, _ ->
            val step = frame % 20
            val part = if (frame >= count * 20) 0f else (if (step <= 10) step else 20 - step) / 10f
            val rest = 0.2126f * (1 - part)
            floatArrayOf(rest + part, rest, rest)
        }
        assertEquals(emptyList(), ramps(3))
        val violation = ramps(4).single()
        assertEquals(FlashKind.Red, violation.kind)
        assertEquals(4, violation.flashesInWorstSecond)
    }

    @Test
    fun `the scaler averages linear light and keeps the place of a color`() {
        val width = 192
        val height = 108
        val frame = ByteArray(width * height * 4)
        for (y in 0 until height) for (x in 0 until width) {
            val pixel = (y * width + x) * 4
            // The left half is red, and the right half a checkerboard of black and white pixels.
            if (x < width / 2) {
                frame[pixel] = -1
            } else if ((x + y) % 2 == 0) {
                for (channel in 0..2) frame[pixel + channel] = -1
            }
        }
        val cells = FlashFrameScaler(width, height).scale(frame)
        assertEquals(listOf(1f, 0f, 0f), cells.take(3))
        val last = cells.takeLast(3)
        assertTrue(last.all { it in 0.49f..0.51f }, "$last")
    }
}
