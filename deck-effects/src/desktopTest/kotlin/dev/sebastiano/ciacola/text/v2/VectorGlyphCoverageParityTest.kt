package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.SpanStyle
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
 * The first and last frames of a size-change move must carry ink closer to the text at rest than
 * plain glyph outlines do (#56). The vector frames fill glyph outlines, which Skia draws without
 * the luminance correction (and, on macOS, the slight emboldening) that the glyph masks of the
 * text at rest get. The coverage remap closes only part of that gap, to keep moving edges steady.
 */
class VectorGlyphCoverageParityTest {

    private class Case(val family: String, val smallSp: Int, val largeSp: Int)

    private class Ink(val sum: Long, val solidPixels: Int)

    private class Limits(val maxSumGap: Double, val maxSolidGap: Double)

    @Test
    fun lightTextOnDarkMovesTowardsTextAtRest() = checkParity(Color.White, background = null, Limits(MAX_SUM_GAP_LIGHT, MAX_SOLID_GAP_LIGHT))

    @Test
    fun darkTextOnLightMovesTowardsTextAtRest() = checkParity(Color.Black, background = Color.White, Limits(MAX_SUM_GAP_DARK, MAX_SOLID_GAP_DARK))

    /**
     * Compares the ink of the text at rest with the vector frame at t=0 (small endpoint) and t=1
     * (large endpoint). Ink is the alpha on a transparent canvas, or how far each pixel is from
     * the [background] colour; solid pixels are those with ink of at least [SOLID_INK].
     */
    private fun checkParity(textColor: Color, background: Color?, limits: Limits) {
        val resolver = MagicTextV2TestSupport.createBundledFontResolver()
        val density = Density(2f)
        val measurer = MagicTextV2TestSupport.createMeasurer(density)
        val renderer = MagicTextV2Renderer()
        val config = MagicTextV2Config(fontResolver = resolver)
        val text = buildAnnotatedString {
            append("Design ")
            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append("crisp ") }
            append("wrapped ")
            withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append("italic ") }
            append("typography")
        }
        val cases = listOf(Case("HankenGrotesk", 22, 56), Case("Inter", 22, 56), Case("Inter", 18, 30))
        val label = if (background == null) "light text, transparent canvas" else "dark text, light canvas"
        val report = StringBuilder("\n=== Size-morph endpoint ink vs text at rest ($label, density 2, CPU raster) ===\n")
        val failures = ArrayList<String>()
        for (case in cases) {
            val small = resolver.resolveTextStyle(case.family, TextStyle(color = textColor, fontSize = case.smallSp.sp))
            val large = resolver.resolveTextStyle(case.family, TextStyle(color = textColor, fontSize = case.largeSp.sp))
            val morph = TextContentV2.Morph(
                StyledTextV2(text, small, maxWidthPx = 4000),
                StyledTextV2(text, large, maxWidthPx = 4000),
                MagicMorphBy.Word,
                schedule = PieceScheduleV2(totalDurationMs = 800, slots = emptyMap()),
                elapsedMs = 0f,
                moveCurve = CurveV2.Linear,
            )
            val plan = renderer.planMorph(morph, measurer, density, config = config)
            assertTrue(
                plan.groups.all { it.sizeChanged && it.sizeMorphAsset?.fromVectorRuns?.isNotEmpty() == true },
                "${case.family} ${case.smallSp}->${case.largeSp}sp must draw every word as a size-change move",
            )
            val w = plan.toPartition.wholeLayout.size.width + 64
            val h = plan.toPartition.wholeLayout.size.height + 64

            fun render(block: DrawScope.() -> Unit): Ink {
                val rgba = MagicTextV2TestSupport.renderCanvasToRgba(w, h, density, clearColorArgb = background?.toArgbInt() ?: 0) {
                    drawContext.transform.translate(32f, 32f)
                    block()
                }
                var sum = 0L
                var solid = 0
                var i = 0
                while (i < rgba.size) {
                    // The red channel stands for the dark text's ink: it is black on white.
                    val ink = if (background == null) rgba[i + 3].toInt() and 0xFF else 255 - (rgba[i].toInt() and 0xFF)
                    sum += ink
                    if (ink >= SOLID_INK) solid++
                    i += 4
                }
                return Ink(sum, solid)
            }

            val endpoints = listOf(
                Triple("${case.smallSp}sp t=0", plan.fromPartition.wholeLayout, 0f),
                Triple("${case.largeSp}sp t=1", plan.toPartition.wholeLayout, 800f),
            )
            for ((name, restLayout, elapsedMs) in endpoints) {
                val rest = render { drawText(restLayout) }
                val frame = render { drawMorphFrame(plan, morph.copy(elapsedMs = elapsedMs), config) }
                val plain = withoutRemap { render { drawMorphFrame(plan, morph.copy(elapsedMs = elapsedMs), config) } }
                val sumDelta = (frame.sum - rest.sum).toDouble() / rest.sum
                val solidDelta = (frame.solidPixels - rest.solidPixels).toDouble() / rest.solidPixels
                val line = "%s %s: ink sum %+.2f%% (outlines only %+.2f%%), solid pixels %+.2f%% (outlines only %+.2f%%)".format(
                    case.family,
                    name,
                    sumDelta * 100,
                    (plain.sum - rest.sum) * 100.0 / rest.sum,
                    solidDelta * 100,
                    (plain.solidPixels - rest.solidPixels) * 100.0 / rest.solidPixels,
                )
                report.appendLine(line)
                val plainSumDelta = (plain.sum - rest.sum).toDouble() / rest.sum
                val plainSolidDelta = (plain.solidPixels - rest.solidPixels).toDouble() / rest.solidPixels
                val ok = if (IS_MACOS) {
                    abs(sumDelta) <= abs(plainSumDelta) * (1 - MIN_SUM_GAIN) &&
                        abs(solidDelta) <= abs(plainSolidDelta) * (1 - MIN_SOLID_GAIN) &&
                        abs(sumDelta) <= limits.maxSumGap &&
                        abs(solidDelta) <= limits.maxSolidGap
                } else {
                    // Other platforms hint and mask glyphs differently, and the limits below were
                    // measured on macOS: there the remap only has to move towards the text at rest.
                    abs(sumDelta) < abs(plainSumDelta) && abs(solidDelta) <= abs(plainSolidDelta)
                }
                if (!ok) failures += line
            }
        }
        println(report)
        assertTrue(failures.isEmpty(), "Vector frames drift from the text at rest:\n${failures.joinToString("\n")}$report")
    }

    private fun <T> withoutRemap(block: () -> T): T {
        VectorGlyphCoverage.enabled = false
        try {
            return block()
        } finally {
            VectorGlyphCoverage.enabled = true
        }
    }

    private fun Color.toArgbInt(): Int =
        ((alpha * 255f).toInt() shl 24) or ((red * 255f).toInt() shl 16) or ((green * 255f).toInt() shl 8) or (blue * 255f).toInt()

    private companion object {
        const val SOLID_INK = 200

        val IS_MACOS = System.getProperty("os.name").orEmpty().lowercase().contains("mac")

        // Measured on macOS (CoreText). With plain outlines the vector frames lacked 6-18% of the
        // ink sum and 6-24% of the solid pixels. The remap runs at a fifth of its full strength
        // (a stronger table makes moving edges wobble), and then the worst gaps are:
        // light text, ink sum 14.7% and solid pixels 20.2%; dark text, 10.1% and 11.9%.
        // Every case loses at least 16.5% of its ink-sum gap and 10.2% of its solid-pixel gap.
        // The limits leave about one percentage point of margin over those numbers.
        const val MAX_SUM_GAP_LIGHT = 0.16
        const val MAX_SOLID_GAP_LIGHT = 0.215
        const val MAX_SUM_GAP_DARK = 0.115
        const val MAX_SOLID_GAP_DARK = 0.13
        const val MIN_SUM_GAIN = 0.14
        const val MIN_SOLID_GAIN = 0.08
    }
}
