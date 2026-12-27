package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MorphDigits
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** A text whose digits roll (`morph.digits`), on the stage. */
class OdometerTextRenderTest {

    private fun deck(from: String, to: String, digits: MorphDigits?, align: String? = null) = DeckDocument(
        id = "odometer",
        stage = compactStage(600, 200),
        fonts = listOf(DeckFontDeclaration(family = "Inter", src = "Inter-Regular.ttf", weight = 400)),
        slides = listOf(
            SlideSpec(
                id = "s",
                background = Fill.Solid("#000000"),
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "number",
                        frame = FrameSpec(20.0, 40.0, 560.0, 120.0),
                        text = TextPayload(RichTextValue.Plain(from), font = "Inter", size = 80.0, color = "#FFFFFF", align = align),
                        builds = listOf(
                            Build.Change(
                                beat = 1,
                                set = buildJsonObject { putJsonObject("text") { put("value", to) } },
                                morph = TextMorphSpec(digits = digits),
                                durationMs = 1000,
                                curve = Curve.Linear,
                            ),
                        ),
                    ),
                ),
            ),
        ),
    )

    private fun DocumentStageHarness.at(fraction: Float): RenderedFrame = seekSegment(valueStateIndex(0, 0), fraction)

    private fun play(
        from: String,
        to: String,
        fractions: List<Float>,
        digits: MorphDigits? = MorphDigits.Odometer,
        reducedMotion: Boolean? = null,
        align: String? = null,
    ): List<RenderedFrame> = DocumentStageHarness(
        deck(from, to, digits, align),
        initialConfig = DocumentRenderConfig(baseDensity = 1f, reducedMotion = reducedMotion, fontsDir = bundledFontsDirPath()),
    ).use { stage -> fractions.map { stage.at(it) } }

    private fun RenderedFrame.inkBox(): List<Int> {
        val inked = (0 until width * height).filter { (rgba[it * 4].toInt() and 0xFF) > 128 }
        assertTrue(inked.isNotEmpty(), "the frame must show text")
        return listOf(inked.minOf { it % width }, inked.first() / width, inked.maxOf { it % width }, inked.last() / width)
    }

    private fun assertDiffers(a: RenderedFrame, b: RenderedFrame, message: String) {
        val pixels = diffFrames(a, b, tolerance = 40).differingPixels
        assertTrue(pixels > 100, "$message ($pixels pixels differ)")
    }

    @Test
    fun `the digits roll only when the text asks for it`() {
        val rolling = play("$199", "$205", listOf(0.55f)).single()
        val plain = play("$199", "$205", listOf(0.55f), digits = null).single()
        assertDiffers(rolling, plain, "the rolling digits look different from the word morph")
    }

    @Test
    fun `the first and last frames are the text at rest`() {
        for ((from, to) in listOf("$99" to "$1,000", "$1,000" to "$99", "-3.5%" to "12.25%")) {
            for (align in listOf(null, "center", "end")) {
                // Without the roll, the first and the last frame are the same. So this must be a roll.
                val rolling = play(from, to, listOf(0.55f), align = align).single()
                val plain = play(from, to, listOf(0.55f), digits = null, align = align).single()
                assertDiffers(rolling, plain, "$from to $to, align $align: the digits roll")
                DocumentStageHarness(deck(from, to, MorphDigits.Odometer, align)).use { stage ->
                    val restBefore = stage.jumpAndSettle(Storyboard.Index(0, 0))
                    val restAfter = stage.jumpAndSettle(Storyboard.Index(0, 1))
                    val where = "$from to $to, align $align"
                    assertFramesEqual(restBefore, stage.at(0f), "$where, first frame")
                    assertFramesEqual(restAfter, stage.at(1f), "$where, last frame")
                    for ((rest, fraction) in listOf(restBefore to 0.0002f, restAfter to 0.9998f)) {
                        val expected = rest.inkBox()
                        val actual = stage.at(fraction).inkBox()
                        assertTrue(
                            expected.indices.all { abs(expected[it] - actual[it]) <= 1 },
                            "$where at $fraction: the text is at $actual, and at rest at $expected",
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `the text around the number stays as it is`() {
        val frames = play("$199", "$205", listOf(0f, 0.3f, 0.55f, 0.8f))
        // Only the "$" is left of x = 60: the frame starts at 20, and the sign is about 50 wide.
        for (frame in frames.drop(1)) {
            val diff = diffFrames(frames.first(), frame, tolerance = 8, excludeBox = intArrayOf(60, 0, 600, 200))
            assertTrue(diff.differingPixelsOutsideBox == 0, "the dollar sign changed (${diff.differingPixelsOutsideBox} pixels)")
        }
    }

    @Test
    fun `a frame does not depend on the frames before it`() {
        val times = listOf(0.12f, 0.37f, 0.55f, 0.81f)
        val forward = play("$99", "$1,250", times)
        val backward = play("$99", "$1,250", times.reversed()).reversed()
        times.forEachIndexed { i, t -> assertFramesEqual(forward[i], backward[i], "at $t", tolerance = 0) }
        assertDiffers(forward[1], forward[2], "the digits move")
    }

    @Test
    fun `a text that cannot roll changes as before`() {
        val times = listOf(0.25f, 0.5f, 0.75f)
        for ((from, to) in listOf("Old" to "New", "10 cats" to "11 dogs")) {
            val rolling = play(from, to, times)
            val plain = play(from, to, times, digits = null)
            times.forEachIndexed { i, t -> assertFramesEqual(plain[i], rolling[i], "$from to $to at $t", tolerance = 0) }
        }
    }

    @Test
    fun `reduced motion plays the same change as without rolling digits`() {
        val times = listOf(0.25f, 0.5f, 0.75f)
        val rolling = play("$199", "$205", times, reducedMotion = true)
        val plain = play("$199", "$205", times, digits = null, reducedMotion = true)
        times.forEachIndexed { i, t -> assertFramesEqual(plain[i], rolling[i], "at $t", tolerance = 0) }
    }
}
