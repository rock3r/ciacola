package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.document.TextTokenizer
import dev.sebastiano.ciacola.effects.v2.CurveV2
import dev.sebastiano.ciacola.effects.v2.EffectArgs
import dev.sebastiano.ciacola.effects.v2.EffectBuildKind
import dev.sebastiano.ciacola.effects.v2.GlyphScramble
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Pieces drawn glyph by glyph (font axis effects, `scramble`, `fontCycle`) must keep the synthetic
 * slant and bold that the paragraph gives a family with no italic or bold face.
 *
 * The bundled Inter, Roboto and Fredoka have no italic face; Hanken Grotesk and JetBrains Mono do.
 * Each check compares the glyph runs with the same piece painted by its paragraph, because glyph
 * shapes and widths differ between platforms.
 */
class GlyphRunSyntheticStyleTest {

    private val density = Density(2f)

    /** One piece of a planned build, with the resolver that its fonts come from. */
    private inner class Subject(val piece: AdmittedPiece, val resolver: DeckFontResolver) {
        val w = piece.layout.size.width + 2 * PAD
        val h = piece.layout.size.height + 2 * PAD

        fun runs(axes: Map<String, Float> = emptyMap(), scramble: GlyphScramble? = null): PieceGlyphRuns =
            assertNotNull(
                AxisPiecePainter.prepare(piece, axes, density, resolver, scramble),
                "the piece must be drawn glyph by glyph",
            )

        fun rest(): ByteArray = render { drawText(piece.layout) }

        fun frame(runs: PieceGlyphRuns): ByteArray =
            render { drawIntoCanvas { runs.draw(it.nativeCanvas, null) } }

        fun inkOf(rgba: ByteArray): TextInk = TextInk.of(rgba, w, h)

        private fun render(block: DrawScope.() -> Unit): ByteArray =
            MagicTextV2TestSupport.renderCanvasToRgba(w, h, density) {
                drawContext.transform.translate(PAD.toFloat(), PAD.toFloat())
                block()
            }
    }

    /**
     * Plans [text] in [family] through the production renderer. [span] covers the whole text and is
     * not clamped to the family's weights, as for a run that sets a weight but no font.
     */
    private fun subject(
        family: String,
        text: String = "llllllll",
        style: TextStyle = TextStyle(),
        span: SpanStyle? = null,
        axes: Map<String, Double> = emptyMap(),
        resolver: DeckFontResolver = MagicTextV2TestSupport.createBundledFontResolver(),
    ): Subject {
        val resolved = resolver.resolveTextStyle(
            family,
            style.copy(color = Color.White, fontSize = 64.sp, lineHeight = 80.sp),
            axes = axes,
        )
        val content = buildAnnotatedString { if (span == null) append(text) else withStyle(span) { append(text) } }
        val slots = TextTokenizer.tokenizeForDelivery(text, DeliveryBy.Word).associate { token ->
            token.address to PieceSlotV2(token.address, startMs = 0, endMs = DURATION_MS, curve = CurveV2.Linear)
        }
        val build = TextContentV2.Build(
            content = StyledTextV2(content, resolved, maxWidthPx = 4000),
            granularity = PartitionGranularity.Word,
            effect = EffectCallV2(MotionPresetDeclarations.SCRAMBLE, EffectBuildKind.Enter, EffectArgs(emptyMap()), CurveV2.Linear),
            schedule = PieceScheduleV2(totalDurationMs = DURATION_MS, slots = slots, defaultCurve = CurveV2.Linear),
            elapsedMs = 0f,
        )
        val plan = MagicTextV2Renderer().planBuild(
            build,
            MagicTextV2TestSupport.createMeasurer(density),
            density,
            config = MagicTextV2Config(fontResolver = resolver),
        )
        assertTrue(plan.partition.admitted && plan.pieceTimings.size == 1, "$family \"$text\" must be one piece")
        return Subject(plan.pieceTimings.single().piece, resolver)
    }

    private fun variable(
        family: String,
        text: String = "llllllll",
        style: TextStyle = TextStyle(),
        span: SpanStyle? = null,
        axes: Map<String, Double> = emptyMap(),
    ): Subject = subject(family, text, style, span, axes, MagicTextV2TestSupport.createAllBundledFontResolver())

    private fun assertSyntheticSlant(slant: Double, what: String) =
        assertTrue(slant > MIN_SYNTHETIC_SLANT, "$what must be a synthetic slant: $slant")

    private fun assertSameSlant(expected: Double, actual: Double, what: String) =
        assertTrue(abs(actual - expected) <= MAX_SLANT_GAP, "$what has slant $actual, expected $expected")

    // The trailing quarter of the characters is scrambled and invisible, so only locked letters show.
    private val lockedOnly = GlyphScramble(fraction = 0.25f, step = 0, seed = 1, characters = "X", dim = 0f)

    @Test
    fun `an axis effect keeps the synthetic italic`() {
        // One character and a whole word take different drawing paths.
        for (text in listOf("l", "llllllll")) {
            val subject = variable("Roboto", text, ITALIC)
            val rest = subject.inkOf(subject.rest())
            assertSyntheticSlant(rest.slant, "Roboto italic \"$text\" at rest")
            val frame = subject.inkOf(subject.frame(subject.runs(axes = mapOf("wght" to 200f))))
            assertSameSlant(rest.slant, frame.slant, "Roboto italic \"$text\" during a wght effect")
        }
    }

    @Test
    fun `an axis effect keeps the synthetic bold`() {
        // Fredoka joins "ll" into a ligature, so this uses another plain letter.
        for (text in listOf("H", "HHHH")) {
            val bold = variable("Fredoka", text, span = SpanStyle(fontWeight = FontWeight.Black))
            val heaviest = variable("Fredoka", text, span = SpanStyle(fontWeight = FontWeight.Bold))
            val rest = bold.inkOf(bold.rest()).sum
            assertTrue(rest > heaviest.inkOf(heaviest.rest()).sum * MIN_BOLD_GAIN, "Fredoka 900 must be emboldened at rest")
            // Rounds to the resting coordinate, which still draws glyph by glyph.
            val frame = bold.inkOf(bold.frame(bold.runs(axes = mapOf("wght" to 0.01f)))).sum
            assertSameInk(rest.toDouble(), frame, "Fredoka 900 \"$text\" during a wght effect")
        }
    }

    /**
     * Guard: the bold is decided from the resting face. The clone of a bold face at a light weight
     * reports that light weight, so deciding from it would embolden glyphs that are meant to thin out.
     */
    @Test
    fun `an axis effect that thins real bold text does not embolden it`() {
        val bold = variable("Roboto", style = TextStyle(fontWeight = FontWeight.Bold))
        val regular = variable("Roboto", style = TextStyle(fontWeight = FontWeight.Normal))
        val frame = bold.inkOf(bold.frame(bold.runs(axes = mapOf("wght" to -300f)))).sum
        assertSameInk(regular.inkOf(regular.rest()).sum.toDouble(), frame, "Roboto 700 thinned to 400")
    }

    /** Guard: a weight set through the `wght` axis is a real weight, at rest and in glyph runs. */
    @Test
    fun `a weight from the wght axis is not emboldened`() {
        val subject = variable("Roboto", style = TextStyle(fontWeight = FontWeight.Black), axes = mapOf("wght" to 350.0))
        val frame = subject.inkOf(subject.frame(subject.runs(axes = mapOf("wght" to 0.01f)))).sum
        assertSameInk(subject.inkOf(subject.rest()).sum.toDouble(), frame, "Roboto at wght 350")
    }

    @Test
    fun `locked letters of a scramble keep the synthetic italic and their place`() {
        val subject = subject("Inter", style = ITALIC)
        val restFrame = subject.rest()
        val lockedFrame = subject.frame(subject.runs(scramble = lockedOnly))
        val rest = subject.inkOf(restFrame)
        assertSyntheticSlant(rest.slant, "Inter italic at rest")
        assertSameSlant(rest.slant, subject.inkOf(lockedFrame).slant, "locked Inter italic letters")

        val restLeft = assertNotNull(MagicTextV2TestSupport.measureSubpixelEdges(restFrame, subject.w, subject.h)).left
        val lockedLeft = assertNotNull(MagicTextV2TestSupport.measureSubpixelEdges(lockedFrame, subject.w, subject.h)).left
        assertTrue(abs(restLeft - lockedLeft) <= 1.0, "the first letter moved from $restLeft to $lockedLeft")
    }

    @Test
    fun `locked letters of a scramble keep the synthetic bold`() {
        // The resolver's heaviest Inter is 700, so 900 is emboldened at rest.
        val bold = subject("Inter", span = SpanStyle(fontWeight = FontWeight.Black))
        val heaviest = subject("Inter", span = SpanStyle(fontWeight = FontWeight.Bold))
        val rest = bold.inkOf(bold.rest()).sum
        assertTrue(rest > heaviest.inkOf(heaviest.rest()).sum * MIN_BOLD_GAIN, "Inter 900 must be emboldened at rest")
        // Six of the eight equal letters are locked.
        val frame = bold.inkOf(bold.frame(bold.runs(scramble = lockedOnly))).sum
        assertSameInk(rest * 0.75, frame, "locked Inter 900 letters")
    }

    @Test
    fun `a swapped-in family without an italic is slanted`() {
        val inter = subject("Inter", style = ITALIC)
        val expected = inter.inkOf(inter.rest()).slant
        assertSyntheticSlant(expected, "Inter italic at rest")
        // JetBrains Mono has its own italic, so its style says nothing about Inter's.
        val subject = subject("JetBrainsMono", style = ITALIC)
        val frame = subject.inkOf(subject.frame(subject.runs(scramble = swapTo("Inter"))))
        assertSameSlant(expected, frame.slant, "Inter swapped into JetBrains Mono italic")
    }

    /** Guard: neither the piece's own style nor its face may slant a real italic once more. */
    @Test
    fun `a real italic is not slanted twice`() {
        val hanken = subject("HankenGrotesk", style = ITALIC)
        val expected = hanken.inkOf(hanken.rest()).slant
        val axis = hanken.inkOf(hanken.frame(hanken.runs(axes = mapOf("wght" to 0.01f))))
        assertSameSlant(expected, axis.slant, "Hanken Grotesk italic during a wght effect")
        val locked = hanken.inkOf(hanken.frame(hanken.runs(scramble = lockedOnly)))
        assertSameSlant(expected, locked.slant, "locked Hanken Grotesk italic letters")

        val inter = subject("Inter", style = ITALIC)
        val swapped = inter.inkOf(inter.frame(inter.runs(scramble = swapTo("HankenGrotesk"))))
        assertSameSlant(expected, swapped.slant, "Hanken Grotesk italic swapped into Inter italic")
    }

    /** The bounds size the shared layer, so ink outside them is cut off. */
    @Test
    fun `scramble ink bounds hold the slanted glyphs`() {
        val subject = subject("Inter", style = ITALIC)
        val cases = mapOf(
            "locked letters" to GlyphScramble(fraction = 0.1f, step = 0, seed = 1, characters = "l"),
            // Each M is squeezed into the cell of an l. The slant is not squeezed with it.
            "squeezed substitutes" to GlyphScramble(fraction = 1f, step = 0, seed = 1, characters = "M"),
        )
        for ((what, scramble) in cases) {
            val runs = subject.runs(scramble = scramble)
            val frame = subject.frame(runs)
            assertSyntheticSlant(subject.inkOf(frame).slant, what)
            val bounds = (runs as BoundedGlyphRuns).inkBounds
            for (y in 0 until subject.h) {
                for (x in 0 until subject.w) {
                    if ((frame[(y * subject.w + x) * 4 + 3].toInt() and 0xFF) <= FAINT_INK) continue
                    val px = x + 0.5f - PAD
                    val py = y + 0.5f - PAD
                    assertTrue(
                        px in bounds.left..bounds.right && py in bounds.top..bounds.bottom,
                        "$what: ink at ($px, $py) is outside ${bounds.left}, ${bounds.top}, ${bounds.right}, ${bounds.bottom}",
                    )
                }
            }
        }
    }

    private fun swapTo(family: String) =
        GlyphScramble(fraction = 0f, step = 0, seed = 1, characters = "", fontFraction = 1f, fonts = listOf(family))

    private fun assertSameInk(expected: Double, actual: Long, what: String) =
        assertTrue(abs(actual - expected) <= expected * MAX_INK_GAP, "$what has ink $actual, expected about $expected")

    private companion object {
        val ITALIC = TextStyle(fontStyle = FontStyle.Italic)
        const val PAD = 64
        const val DURATION_MS = 1000
        const val FAINT_INK = 8

        // As in VectorFrameSyntheticStyleTest: a synthetic italic at rest leans by about 0.25.
        const val MIN_SYNTHETIC_SLANT = 0.15
        const val MAX_SLANT_GAP = 0.03

        // Synthetic bold adds well over 5% ink at this size, so 4% tells the two apart.
        const val MIN_BOLD_GAIN = 1.05
        const val MAX_INK_GAP = 0.04
    }
}
