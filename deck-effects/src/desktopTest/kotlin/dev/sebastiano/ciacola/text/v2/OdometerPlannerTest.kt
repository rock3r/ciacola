package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.document.DigitRoll
import dev.sebastiano.ciacola.document.MorphDigits
import dev.sebastiano.ciacola.effects.v2.CurveV2
import kotlin.math.abs
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The wheels that a text change gets from its fonts and its duration, and the shape of a wheel. */
class OdometerPlannerTest {

    @BeforeTest
    fun loadSkia() = MagicTextV2TestSupport.ensureComposeRegistered()

    private val density = Density(1f)
    private val resolver = MagicTextV2TestSupport.createBundledFontResolver()
    private val config = MagicTextV2Config(fontResolver = resolver)

    private fun styled(text: String, sizeSp: Int = 80, color: Color = Color.White) = StyledTextV2(
        AnnotatedString(text),
        resolver.resolveTextStyle("Inter", TextStyle(color = color, fontSize = sizeSp.sp)),
        maxWidthPx = 4000,
    )

    /** A text in a box of 800 pixels, so that [align] moves it. */
    private fun boxed(text: AnnotatedString, weight: Int, align: TextAlign) = StyledTextV2(
        text,
        resolver.resolveTextStyle(
            "Inter",
            TextStyle(color = Color.White, fontSize = 80.sp, fontWeight = FontWeight(weight), textAlign = align),
        ),
        maxWidthPx = 800,
        minWidthPx = 800,
    )

    private fun plan(
        from: StyledTextV2,
        to: StyledTextV2,
        durationMs: Int = 1000,
        config: MagicTextV2Config = this.config,
        digits: MorphDigits? = MorphDigits.Odometer,
    ): OdometerPlan? {
        val measurer = MagicTextV2TestSupport.createMeasurer(density)
        val morph = TextContentV2.Morph(
            from = from,
            to = to,
            schedule = PieceScheduleV2(totalDurationMs = durationMs, slots = emptyMap()),
            elapsedMs = 0f,
            moveCurve = CurveV2.Linear,
            digits = digits,
        )
        val morphPlan = MagicTextV2Renderer().planMorph(morph, measurer, density, config = config)
        fun odometer() = morphPlan.odometerFor(morph.digits, morph.schedule, morph.moveCurve, measurer, density, config)
        return odometer().also { assertSame(it, odometer(), "the wheels are made only once") }
    }

    @Test
    fun `numbers in the same style roll`() {
        val plan = assertNotNull(plan(styled("$99"), styled("$1,000")))
        assertEquals(6, plan.lines.single().items.size, "a sign, four wheels and a comma")
        assertNotNull(plan(styled("$99", color = Color.White.copy(alpha = 0.3f)), styled("$1,000", color = Color.White.copy(alpha = 0.3f))))
    }

    @Test
    fun `a sign that has another glyph next to a digit does not stop the roll`() {
        val pairs = listOf(
            "-3.5%" to "12.25%", "-3" to "12", "+12%" to "-7%", "1:30" to "1:45", "(10)" to "(11)", "~40%" to "~74%",
        )
        for ((from, to) in pairs) {
            for (weight in listOf(400, 700)) {
                for (align in listOf(TextAlign.Start, TextAlign.Center)) {
                    val rolling = plan(boxed(AnnotatedString(from), weight, align), boxed(AnnotatedString(to), weight, align))
                    assertNotNull(rolling, "$from to $to, weight $weight, $align")
                }
            }
        }
    }

    @Test
    fun `each still piece has only its own ink`() {
        fun coloured(number: String) = buildAnnotatedString {
            append("Now -$number% up")
            addStyle(SpanStyle(color = Color.Red, shadow = Shadow(Color.Blue, Offset(3f, 3f))), 0, 5)
            addStyle(SpanStyle(color = Color.Green), 5, length)
        }
        val plan = assertNotNull(plan(boxed(coloured("38"), 400, TextAlign.Center), boxed(coloured("41"), 400, TextAlign.Center)))
        val still = plan.lines.single().items.filter { it.layout != null }
        assertEquals(3, still.size, "the words before, the sign, and the words after")
        for (item in still) {
            val ink = assertNotNull(PieceInkBounds.measureSingleLayoutInkBounds(item.layout!!))
            // The measured box is 4 pixels wider than the ink on each side, and the shadow adds 3.
            val places = item.layoutX - 8f..item.layoutX + item.fromAdvance + 8f
            assertTrue(ink.left in places && ink.right in places, "ink from ${ink.left} to ${ink.right}, the piece is at $places")
        }
    }

    @Test
    fun `other changes keep the morph that they had`() {
        assertNull(plan(styled("$99"), styled("$1,000"), digits = null), "the option is not set")
        assertNull(plan(styled("$99"), styled("$1,000"), config = config.copy(reducedMotion = true)), "reduced motion")
        assertNull(plan(styled("$99"), styled("$1,000", sizeSp = 60)), "another size")
        assertNull(plan(styled("$99"), styled("$1,000", color = Color.Red)), "another colour")
        assertNull(plan(styled("$99"), styled("$1,000"), durationMs = 30), "too short to turn one digit")
        assertNull(plan(styled("ten"), styled("eleven")), "no number")
    }

    @Test
    fun `the steepest part of the curve sets how far a wheel can turn`() {
        assertEquals(1f, OdometerPlanner.peakSlope(CurveV2.Linear, 1000f), 0.01f)
        val eased = OdometerPlanner.peakSlope(CurveV2.EaseInOut, 1000f)
        assertTrue(eased > 1.2f, "an eased curve is faster in the middle ($eased)")
        val steps = DigitRoll.maxSteps(1000f, eased)
        val perFrame = (0 until 60).maxOf { i ->
            abs(CurveV2.EaseInOut.sample((i + 1) / 60f, 1000f) - CurveV2.EaseInOut.sample(i / 60f, 1000f)) * steps
        }
        assertTrue(perFrame <= 0.4f + 1e-3f, "a wheel turns $perFrame of a digit in one frame")
    }

    @Test
    fun `a wheel at rest shows one digit in full`() {
        assertEquals(0f, OdometerDrum.offset(0f))
        assertEquals(1f, OdometerDrum.scale(0f))
        assertEquals(1f, OdometerDrum.windowAlpha(0.5f), "the window does not cut the digit in front")
        val nextTop = OdometerDrum.offset(1f) - OdometerDrum.scale(1f) / 2f
        assertEquals(0f, OdometerDrum.windowAlpha(nextTop), "the next digit does not show")
        val alphas = (0..100).map { OdometerDrum.windowAlpha(it / 100f) }
        assertTrue(alphas.zipWithNext().all { (a, b) -> b <= a }, "the window only gets darker to the rim")
    }
}
