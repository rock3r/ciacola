package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import dev.bnorm.storyboard.text.magic.MorphBy as MagicMorphBy
import dev.sebastiano.ciacola.effects.v2.CurveV2
import dev.sebastiano.ciacola.text.v2.MagicTextV2Drawing.drawMorphFrame
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The vector frames of a size-change move must keep the synthetic slant and bold that the text at
 * rest gets when the font has no matching face (#654). The bundled Inter has no italic face and
 * no face above weight 700, so Skia skews or emboldens its glyphs at rest. HankenGrotesk has a
 * real italic face, so its frames must not get a second slant.
 */
class VectorFrameSyntheticStyleTest {

    private class Ink(val slant: Double, val sum: Long)

    private class Endpoint(val name: String, val rest: Ink, val frame: Ink)

    @Test
    fun syntheticItalicKeepsItsSlantInVectorFrames() {
        for (endpoint in measure("Inter", SpanStyle(fontStyle = FontStyle.Italic))) {
            assertTrue(
                endpoint.rest.slant > MIN_SYNTHETIC_SLANT,
                "Inter italic must be a synthetic slant at rest (${endpoint.name}): ${endpoint.rest.slant}",
            )
            assertTrue(
                abs(endpoint.frame.slant - endpoint.rest.slant) <= MAX_SLANT_GAP,
                "Inter italic vector frame (${endpoint.name}) has slant ${endpoint.frame.slant}, " +
                    "the text at rest has ${endpoint.rest.slant}",
            )
        }
    }

    @Test
    fun realItalicFaceGetsNoExtraSlantInVectorFrames() {
        for (endpoint in measure("HankenGrotesk", SpanStyle(fontStyle = FontStyle.Italic))) {
            assertTrue(
                abs(endpoint.frame.slant - endpoint.rest.slant) <= MAX_SLANT_GAP,
                "HankenGrotesk italic vector frame (${endpoint.name}) has slant ${endpoint.frame.slant}, " +
                    "the text at rest has ${endpoint.rest.slant}",
            )
        }
    }

    /**
     * Weight 900 on Inter resolves to the 700 face and Skia emboldens it at rest. Plain outlines
     * already carry a little less ink than the glyph masks at rest (#56), so the check compares
     * the synthetic bold gap with the gap of the real 700 face rather than with zero.
     */
    @Test
    fun syntheticBoldKeepsItsWeightInVectorFrames() {
        val synthetic = measure("Inter", SpanStyle(fontWeight = FontWeight.Black))
        val real = measure("Inter", SpanStyle(fontWeight = FontWeight.Bold))
        for ((s, r) in synthetic.zip(real)) {
            val syntheticGap = abs(s.frame.sum - s.rest.sum).toDouble() / s.rest.sum
            val realGap = abs(r.frame.sum - r.rest.sum).toDouble() / r.rest.sum
            assertTrue(
                syntheticGap <= realGap + MAX_EXTRA_BOLD_INK_GAP,
                "Inter weight 900 vector frame (${s.name}) misses %.1f%% of the ink at rest, the 700 face misses %.1f%%"
                    .format(syntheticGap * 100, realGap * 100),
            )
        }
    }

    /**
     * Draws "Design lll" with [span] on the last word, at rest and as a vector frame, at both
     * endpoints of an 18sp to 30sp move. Only the ink right of "Design " is measured.
     */
    private fun measure(family: String, span: SpanStyle): List<Endpoint> {
        val resolver = MagicTextV2TestSupport.createBundledFontResolver()
        val density = Density(2f)
        val measurer = MagicTextV2TestSupport.createMeasurer(density)
        val renderer = MagicTextV2Renderer()
        val config = MagicTextV2Config(fontResolver = resolver)
        val text = buildAnnotatedString {
            append(PREFIX)
            withStyle(span) { append("lll") }
        }
        val small = resolver.resolveTextStyle(family, TextStyle(color = Color.White, fontSize = 18.sp))
        val large = resolver.resolveTextStyle(family, TextStyle(color = Color.White, fontSize = 30.sp))
        val morph = TextContentV2.Morph(
            StyledTextV2(text, small, maxWidthPx = 4000),
            StyledTextV2(text, large, maxWidthPx = 4000),
            MagicMorphBy.Word,
            schedule = PieceScheduleV2(totalDurationMs = DURATION_MS, slots = emptyMap()),
            elapsedMs = 0f,
            moveCurve = CurveV2.Linear,
        )
        val plan = renderer.planMorph(morph, measurer, density, config = config)
        assertTrue(
            plan.groups.all { it.sizeChanged && it.sizeMorphAsset?.fromVectorRuns?.isNotEmpty() == true },
            "$family must draw every word as a size-change move",
        )

        fun endpoint(name: String, layout: TextLayoutResult, elapsedMs: Float): Endpoint {
            val w = layout.size.width + 2 * PAD
            val h = layout.size.height + 2 * PAD
            // Synthetic italic leans right from the baseline, so nothing crosses this edge leftwards.
            val left = (layout.getBoundingBox(PREFIX.length).left + PAD).toInt() - 1

            fun render(block: DrawScope.() -> Unit): Ink {
                val rgba = MagicTextV2TestSupport.renderCanvasToRgba(w, h, density) {
                    drawContext.transform.translate(PAD.toFloat(), PAD.toFloat())
                    block()
                }
                return inkOf(rgba, w, h, left)
            }
            return Endpoint(
                name = name,
                rest = render { drawText(layout) },
                frame = render { drawMorphFrame(plan, morph.copy(elapsedMs = elapsedMs), config) },
            )
        }
        return listOf(
            endpoint("18sp t=0", plan.fromPartition.wholeLayout, 0f),
            endpoint("30sp t=1", plan.toPartition.wholeLayout, DURATION_MS.toFloat()),
        )
    }

    /**
     * The slant is how far the ink centre moves right per pixel up, from the bottom quarter of
     * the ink rows to the top quarter. Upright "l" stems give about 0, a -1/4 skew about 0.25.
     */
    private fun inkOf(rgba: ByteArray, w: Int, h: Int, left: Int): Ink {
        fun alpha(x: Int, y: Int) = rgba[(y * w + x) * 4 + 3].toInt() and 0xFF
        var top = -1
        var bottom = -1
        var sum = 0L
        for (y in 0 until h) {
            var rowHasInk = false
            for (x in left until w) {
                val a = alpha(x, y)
                sum += a
                if (a >= ROW_INK) rowHasInk = true
            }
            if (rowHasInk) {
                if (top < 0) top = y
                bottom = y
            }
        }
        check(top >= 0) { "No ink right of the prefix" }
        val band = ((bottom - top + 1) / 4).coerceAtLeast(1)

        fun centre(y0: Int, y1: Int): Pair<Double, Double> {
            var sx = 0.0
            var sy = 0.0
            var total = 0.0
            for (y in y0..y1) {
                for (x in left until w) {
                    val a = alpha(x, y).toDouble()
                    sx += a * x
                    sy += a * y
                    total += a
                }
            }
            return sx / total to sy / total
        }
        val (topX, topY) = centre(top, top + band - 1)
        val (bottomX, bottomY) = centre(bottom - band + 1, bottom)
        return Ink(slant = (topX - bottomX) / (bottomY - topY), sum = sum)
    }

    private companion object {
        const val PREFIX = "Design "
        const val PAD = 32
        const val DURATION_MS = 800
        const val ROW_INK = 32

        // Measured at density 2 over the same sweep: the synthetic italic at rest has a slant of
        // 0.248 to 0.250, and the vector frames stay within 0.006 of it on macOS and Linux.
        // Before the fix the frames had 0.000.
        const val MIN_SYNTHETIC_SLANT = 0.15
        const val MAX_SLANT_GAP = 0.03

        val IS_MACOS = System.getProperty("os.name").orEmpty().startsWith("Mac")

        // How much larger the weight 900 ink gap may be than the 700 face's gap. Skia emboldens
        // the outlines on both platforms, but the glyph masks at rest are emboldened by CoreText
        // on macOS and by FreeType on Linux, so the gaps differ. Measured over 14 to 56sp at both
        // ends of 18-30, 22-56, 14-40, 24-36 and 30-18sp moves; other platforms use the Linux bound.
        // macOS: the 900 gap is always smaller, by 4.1 to 8.2 points (18sp: 1.2% against 6.2%).
        // Linux (FreeType): at most 2.9 points larger (18sp: 5.1% against 2.2%; 14sp: 7.0% against
        // 4.8%). Without the synthetic bold, the 900 gap is 12.0 to 13.6% on macOS and 14.1 to
        // 22.9% on Linux, so both bounds still catch it.
        val MAX_EXTRA_BOLD_INK_GAP = if (IS_MACOS) 0.0 else 0.035
    }
}
