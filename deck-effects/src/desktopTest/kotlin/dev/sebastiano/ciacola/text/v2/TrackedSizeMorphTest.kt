package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.bnorm.storyboard.text.magic.MorphBy as MagicMorphBy
import dev.sebastiano.ciacola.effects.v2.CurveV2
import dev.sebastiano.ciacola.text.v2.MagicTextV2Drawing.drawMorphFrame
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.skia.Paint as SkiaPaint

/**
 * A size-change move of text with letter spacing must start and end on the text at rest, letter by
 * letter, and move each letter in a straight line in between. The move scales one large layout, and
 * the scale used to shrink the letter spacing with it, so the word jumped at one end.
 */
@OptIn(ExperimentalTestApi::class)
class TrackedSizeMorphTest {

    /** The left and right edge of one letter, in canvas pixels. */
    private class Letter(val left: Double, val right: Double) {
        val center: Double get() = (left + right) / 2
    }

    private class Fixture(from: StyledTextV2, to: StyledTextV2) {
        val density = Density(DENSITY)
        val config = MagicTextV2Config(fontResolver = MagicTextV2TestSupport.createBundledFontResolver())
        val morph = TextContentV2.Morph(
            from,
            to,
            MagicMorphBy.Word,
            schedule = PieceScheduleV2(totalDurationMs = DURATION_MS, slots = emptyMap()),
            elapsedMs = 0f,
            moveCurve = CurveV2.Linear,
        )
        val plan = MagicTextV2Renderer().planMorph(morph, MagicTextV2TestSupport.createMeasurer(density), density, config = config)
        val asset: SizeMorphAsset = assertNotNull(plan.groups.single().sizeMorphAsset, "the word must be one size-change move")
        private val fromLayout = plan.fromPartition.wholeLayout
        private val toLayout = plan.toPartition.wholeLayout
        val w = maxOf(fromLayout.size.width, toLayout.size.width) + PAD * 2
        val h = maxOf(fromLayout.size.height, toLayout.size.height) + PAD * 2

        fun render(block: DrawScope.() -> Unit): ByteArray =
            MagicTextV2TestSupport.renderCanvasToRgba(w, h, density) {
                drawContext.transform.translate(PAD.toFloat(), PAD.toFloat())
                block()
            }

        fun rest(atEnd: Boolean): ByteArray = render { drawText(if (atEnd) toLayout else fromLayout) }

        fun frame(progress: Float): ByteArray =
            render { drawMorphFrame(plan, morph.copy(elapsedMs = progress * DURATION_MS), config) }

        /** The row just above the baseline at rest, so that an underline stays out of the letters. */
        fun rowsAboveBaseline(atEnd: Boolean): Int = PAD + (if (atEnd) toLayout else fromLayout).firstBaseline.toInt() - 1

        /** The letters in the first [rows] rows: runs of columns with at least half coverage. */
        fun letters(rgba: ByteArray, rows: Int = h): List<Letter> {
            val columns = DoubleArray(w) { x ->
                var max = 0
                for (y in 0 until rows) max = maxOf(max, rgba[(y * w + x) * 4 + 3].toInt() and 0xFF)
                max / 255.0
            }
            val out = ArrayList<Letter>()
            var left = 0.0
            for (x in 1 until w) {
                val a = columns[x - 1]
                val b = columns[x]
                if (a < 0.5 && b >= 0.5) left = x - 1 + (0.5 - a) / (b - a)
                if (a >= 0.5 && b < 0.5) out += Letter(left, x - 1 + (a - 0.5) / (a - b))
            }
            return out
        }
    }

    private fun label(
        sizeSp: Int,
        tracking: TextUnit,
        color: Color = Color.White,
        text: AnnotatedString = AnnotatedString(WORD),
        shadow: Shadow? = null,
        family: String = "Inter",
    ): StyledTextV2 {
        val style = TextStyle(color = color, fontSize = sizeSp.sp, letterSpacing = tracking, shadow = shadow)
        return StyledTextV2(text, MagicTextV2TestSupport.createBundledFontResolver().resolveTextStyle(family, style), maxWidthPx = 4000)
    }

    private fun assertLetters(expected: List<Letter>, actual: List<Letter>, tolerancePx: Double, where: String) {
        assertEquals(LETTERS, expected.size, "$where: the text at rest must show each letter apart")
        assertEquals(expected.size, actual.size, "$where: wrong number of letters")
        for (i in expected.indices) {
            val off = maxOf(abs(expected[i].left - actual[i].left), abs(expected[i].right - actual[i].right))
            assertTrue(off <= tolerancePx, "$where: letter $i is %.2f px off".format(off))
        }
    }

    /** Checks both end frames against the text at rest, and the frames between them for straight paths. */
    private fun checkMove(
        from: StyledTextV2,
        to: StyledTextV2,
        endTolerancePx: Double = EDGE_TOLERANCE_PX,
        pathTolerancePx: Double = 1.0,
        vector: Boolean = true,
    ) {
        val fixture = Fixture(from, to)
        assertEquals(vector, fixture.asset.fromVectorRuns != null, "the fixture must use the expected drawing path")
        val first = fixture.letters(fixture.rest(atEnd = false))
        val last = fixture.letters(fixture.rest(atEnd = true))
        assertLetters(first, fixture.letters(fixture.frame(0f)), endTolerancePx, "first frame")
        assertLetters(last, fixture.letters(fixture.frame(1f)), endTolerancePx, "last frame")
        for (progress in listOf(0.02f, 0.25f, 0.5f, 0.75f, 0.98f)) {
            val letters = fixture.letters(fixture.frame(progress))
            assertEquals(LETTERS, letters.size, "progress $progress: wrong number of letters")
            for (i in letters.indices) {
                val expected = first[i].center + (last[i].center - first[i].center) * progress
                val off = abs(expected - letters[i].center)
                assertTrue(off <= pathTolerancePx, "progress $progress: letter $i is %.2f px off its path".format(off))
            }
        }
    }

    @Test
    fun sameTrackingGrows() = runComposeUiTest { checkMove(label(24, 8.sp), label(48, 8.sp)) }

    @Test
    fun sameTrackingShrinks() = runComposeUiTest { checkMove(label(48, 8.sp), label(24, 8.sp)) }

    /** The spacing keeps its share of the size here, so it is the same at both ends of the large layout. */
    @Test
    fun trackingGrowsWithTheSize() = runComposeUiTest { checkMove(label(24, 3.sp), label(48, 6.sp)) }

    @Test
    fun trackingChangesAgainstTheSize() = runComposeUiTest { checkMove(label(24, 10.sp), label(48, 3.sp)) }

    @Test
    fun trackingInEmChanges() = runComposeUiTest { checkMove(label(24, 0.1.em), label(48, 0.3.em)) }

    /**
     * Spacing in em follows the font size of its own style, also when that size is relative. A later
     * style that changes only the size leaves the spacing as it is. The shadow makes the text draw from
     * its layouts, because outlines do not support relative sizes.
     */
    @Test
    fun trackingInEmFollowsARelativeFontSize() = runComposeUiTest {
        val shadow = Shadow(Color.Black.copy(alpha = 0.2f), Offset(2f, 2f), 3f)
        val oneStyle = buildAnnotatedString {
            withStyle(SpanStyle(fontSize = 2.em, letterSpacing = 0.2.em)) { append(WORD) }
        }
        val sizeAfterSpacing = buildAnnotatedString {
            withStyle(SpanStyle(letterSpacing = 0.4.em)) { withStyle(SpanStyle(fontSize = 2.em)) { append(WORD) } }
        }
        for (text in listOf(oneStyle, sizeAfterSpacing)) {
            checkMove(
                label(24, TextUnit.Unspecified, text = text, shadow = shadow),
                label(48, TextUnit.Unspecified, text = text, shadow = shadow),
                endTolerancePx = 1.5,
                pathTolerancePx = 1.5,
                vector = false,
            )
        }
    }

    @Test
    fun trackingAppears() = runComposeUiTest {
        // Letters with straight sides stay apart even without tracking.
        val text = AnnotatedString("MINIMUM")
        checkMove(label(24, TextUnit.Unspecified, text = text), label(48, 6.sp, text = text))
    }

    /** A colour change cross-fades two layouts. Both must use the same spacing, or letters double. */
    @Test
    fun trackedColourChangeKeepsLettersSingle() =
        runComposeUiTest { checkMove(label(24, 8.sp), label(48, 3.sp, color = Color.Red)) }

    /** The tracking sits on a run and not on the paragraph, and only covers a part of the word. */
    @Test
    fun trackedRunInsideAWord() = runComposeUiTest {
        fun partly(tracking: TextUnit) = buildAnnotatedString {
            append(WORD.take(3))
            withStyle(SpanStyle(letterSpacing = tracking)) { append(WORD.drop(3)) }
        }
        checkMove(label(24, 2.sp, text = partly(8.sp)), label(48, 2.sp, text = partly(8.sp)))
    }

    /**
     * Only the second half of the word gets letter spacing, and it starts inside the "ffi" ligature.
     * The end without spacing must still show the ligature.
     */
    @Test
    fun spacingThatStartsInsideALigatureKeepsItAtTheOtherEnd() = runComposeUiTest {
        fun office(tracking: TextUnit) = buildAnnotatedString {
            append("off")
            withStyle(SpanStyle(letterSpacing = tracking)) { append("ice") }
        }
        val plain = AnnotatedString("office")
        val family = "HankenGrotesk"
        for (spacedAtEnd in listOf(true, false)) {
            val from = label(24, TextUnit.Unspecified, text = if (spacedAtEnd) plain else office(8.sp), family = family)
            val to = label(48, TextUnit.Unspecified, text = if (spacedAtEnd) office(8.sp) else plain, family = family)
            val fixture = Fixture(from, to)
            for (atEnd in listOf(false, true)) {
                val where = "spaced at the ${if (spacedAtEnd) "end" else "start"}, ${if (atEnd) "last" else "first"} frame"
                val rest = fixture.letters(fixture.rest(atEnd))
                val frame = fixture.letters(fixture.frame(if (atEnd) 1f else 0f))
                assertEquals(rest.size, frame.size, "$where: wrong number of shapes")
                for (i in rest.indices) {
                    val off = maxOf(abs(rest[i].left - frame[i].left), abs(rest[i].right - frame[i].right))
                    assertTrue(off <= 1.5, "$where: shape $i is %.2f px off".format(off))
                }
            }
            assertNull(
                fixture.asset.fromVectorRuns,
                "spaced at the ${if (spacedAtEnd) "end" else "start"}: outlines cut inside the ligature must not be drawn",
            )
        }
    }

    /** Without a ligature at the border, the same kind of change still draws outlines. */
    @Test
    fun spacingThatStartsInsideAWordDrawsOutlines() = runComposeUiTest {
        val text = "MINIMUM"
        val spaced = buildAnnotatedString {
            append(text.take(3))
            withStyle(SpanStyle(letterSpacing = 8.sp)) { append(text.drop(3)) }
        }
        checkMove(label(24, TextUnit.Unspecified, text = AnnotatedString(text)), label(48, TextUnit.Unspecified, text = spaced))
    }

    /** A shadow has no outline, so the text draws from its layout instead. */
    @Test
    fun rasterFallbackFollowsTheSpacingToo() = runComposeUiTest {
        // Faint enough to stay below half coverage, so only the letters count.
        val shadow = Shadow(Color.Black.copy(alpha = 0.2f), Offset(2f, 2f), 3f)
        checkMove(label(24, 8.sp, shadow = shadow), label(48, 8.sp, shadow = shadow), endTolerancePx = 1.5, pathTolerancePx = 1.5, vector = false)
        checkMove(label(48, 8.sp, shadow = shadow), label(24, 8.sp, shadow = shadow), endTolerancePx = 1.5, pathTolerancePx = 1.5, vector = false)
    }

    @Test
    fun underlineCoversTheTrackedWordAtBothEnds() = runComposeUiTest {
        val underlined = buildAnnotatedString {
            withStyle(SpanStyle(textDecoration = TextDecoration.Underline)) { append(WORD) }
        }
        val fixture = Fixture(label(24, 8.sp, text = underlined), label(48, 8.sp, text = underlined))
        for (atEnd in listOf(false, true)) {
            val where = if (atEnd) "last frame" else "first frame"
            val rest = fixture.rest(atEnd)
            val frame = fixture.frame(if (atEnd) 1f else 0f)
            val rows = fixture.rowsAboveBaseline(atEnd)
            assertLetters(fixture.letters(rest, rows), fixture.letters(frame, rows), EDGE_TOLERANCE_PX, where)
            // Over all rows the underline joins the letters into one long run of columns.
            val restLine = fixture.letters(rest).single()
            val frameLine = fixture.letters(frame).single()
            assertTrue(abs(restLine.left - frameLine.left) <= 1.0, "$where: the underline starts in the wrong place")
            assertTrue(abs(restLine.right - frameLine.right) <= 1.0, "$where: the underline ends in the wrong place")
        }
    }

    /**
     * Text without letter spacing takes none of the new path: one layout, glyphs with one position,
     * and the same pixels as drawing those outlines at their fixed places.
     */
    @Test
    fun untrackedTextDrawsAsBefore() = runComposeUiTest {
        val underlined = buildAnnotatedString {
            withStyle(SpanStyle(textDecoration = TextDecoration.Underline)) { append(WORD) }
        }
        val fixture = Fixture(label(24, TextUnit.Unspecified, text = underlined), label(48, 0.sp, text = underlined))
        val asset = fixture.asset
        assertNull(asset.fromSpacing, "untracked text must not lay out a second spacing")
        val runs = assertNotNull(asset.fromVectorRuns)
        assertTrue(runs.all { run -> run.bar == null && run.glyphs.all { it.endX == it.x } }, "untracked glyphs must not move apart")

        VectorGlyphCoverage.enabled = false
        try {
            for (t in listOf(0f, 0.25f, 0.75f, 1f)) {
                fun mix(a: Float, b: Float) = a + (b - a) * t
                val expected = fixture.render {
                    val canvas = drawContext.canvas.nativeCanvas
                    canvas.save()
                    canvas.translate(
                        mix(asset.fromCalibratedX, asset.toCalibratedX),
                        mix(asset.fromCalibratedBaselineY, asset.toCalibratedBaselineY),
                    )
                    canvas.scale(mix(asset.fromScaleX, asset.toScaleX), mix(asset.fromScaleY, asset.toScaleY))
                    SkiaPaint().use { paint ->
                        paint.isAntiAlias = true
                        for (run in runs) {
                            paint.color = run.argbColor
                            for (glyph in run.glyphs) {
                                canvas.save()
                                canvas.translate(glyph.x, glyph.y)
                                canvas.drawPath(glyph.path, paint)
                                canvas.restore()
                            }
                            run.decorationPath?.let { canvas.drawPath(it, paint) }
                        }
                    }
                    canvas.restore()
                }
                val diff = MagicTextV2TestSupport.compareRgba(expected, fixture.frame(t), tolerance = 0)
                assertEquals(0, diff.maxDelta, "untracked text changed at progress $t")
            }
        } finally {
            VectorGlyphCoverage.enabled = true
        }
    }

    private companion object {
        const val WORD = "ROADMAP"
        const val LETTERS = 7
        const val DENSITY = 2f
        const val DURATION_MS = 1000
        const val PAD = 32

        /**
         * Text at rest and outlines round the edges of small letters differently, by up to about
         * 1 px at any letter spacing.
         */
        const val EDGE_TOLERANCE_PX = 1.25
    }
}
