package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import dev.bnorm.storyboard.text.magic.MorphBy as MagicMorphBy
import dev.sebastiano.ciacola.effects.v2.CurveV2
import dev.sebastiano.ciacola.text.v2.MagicTextV2Drawing.drawMorphFrame
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Hebrew, alone and next to Latin or numbers, is delivered by word and keeps its place in a move that changes its size. */
@OptIn(ExperimentalTestApi::class)
class RightToLeftMorphTest {

    private val density = Density(2f)
    private val config = MagicTextV2Config(fontResolver = MagicTextV2TestSupport.createAllBundledFontResolver())

    private fun styled(text: AnnotatedString, sizeSp: Int, direction: TextDirection): StyledTextV2 {
        val style = TextStyle(color = Color.White, fontSize = sizeSp.sp, textAlign = TextAlign.Left, textDirection = direction)
        return StyledTextV2(text, assertNotNull(config.fontResolver).resolveTextStyle("Assistant", style), maxWidthPx = 4000)
    }

    private fun assertWordPieces(text: String, direction: TextDirection) {
        val partition = MagicTextV2Renderer().admitPartition(
            styled = styled(AnnotatedString(text), 40, direction),
            requestedGranularity = PartitionGranularity.Word,
            measurer = MagicTextV2TestSupport.createMeasurer(density),
            density = density,
            config = config,
        )
        assertTrue(partition.admitted, partition.refusalReason)
        val words = partition.pieces.map { text.substring(it.start, it.end) }
        assertTrue(words == text.split(' '), "each word of \"$text\" is a piece, got $words")
    }

    @Test
    fun aNumberBetweenHebrewWordsIsItsOwnPiece() = runComposeUiTest {
        assertWordPieces("Show שלום 42 עולם", TextDirection.Ltr)
    }

    @Test
    fun aLatinWordWithItsCommaInAHebrewLineIsItsOwnPiece() = runComposeUiTest {
        assertWordPieces("שלום abc, עולם", TextDirection.Rtl)
    }

    /** The left and right edge of the pixels that [matches] accepts by red, green, blue and alpha. */
    private fun edges(rgba: ByteArray, width: Int, matches: (Int, Int, Int, Int) -> Boolean): IntRange {
        var left = Int.MAX_VALUE
        var right = -1
        for (i in 0 until rgba.size / 4) {
            fun channel(c: Int) = rgba[i * 4 + c].toInt() and 0xFF
            if (!matches(channel(0), channel(1), channel(2), channel(3))) continue
            left = minOf(left, i % width)
            right = maxOf(right, i % width)
        }
        assertTrue(right >= 0, "the frame shows the text")
        return left..right
    }

    private fun checkSizeMove(
        text: AnnotatedString,
        direction: TextDirection,
        matches: (Int, Int, Int, Int) -> Boolean = { _, _, _, a -> a > 127 },
    ) {
        val morph = TextContentV2.Morph(
            styled(text, 30, direction),
            styled(text, 60, direction),
            MagicMorphBy.Word,
            schedule = PieceScheduleV2(totalDurationMs = DURATION_MS, slots = emptyMap()),
            elapsedMs = 0f,
            moveCurve = CurveV2.Linear,
        )
        val plan = MagicTextV2Renderer().planMorph(morph, MagicTextV2TestSupport.createMeasurer(density), density, config = config)
        assertNotNull(plan.groups.single().sizeMorphAsset, "the text must be one size-change move")
        val to = plan.toPartition.wholeLayout
        // Room for a word drawn one width too far to the right.
        val width = to.size.width * 2 + PAD * 2
        val height = to.size.height + PAD * 2
        fun rest(atEnd: Boolean) = edges(
            MagicTextV2TestSupport.renderCanvasToRgba(width, height, density) {
                drawContext.transform.translate(PAD.toFloat(), PAD.toFloat())
                drawText(if (atEnd) to else plan.fromPartition.wholeLayout)
            },
            width,
            matches,
        )
        val first = rest(atEnd = false)
        val last = rest(atEnd = true)
        for (progress in listOf(0.02f, 0.5f, 0.98f)) {
            val frame = edges(
                MagicTextV2TestSupport.renderCanvasToRgba(width, height, density) {
                    drawContext.transform.translate(PAD.toFloat(), PAD.toFloat())
                    drawMorphFrame(plan, morph.copy(elapsedMs = progress * DURATION_MS), config)
                },
                width,
                matches,
            )
            val left = first.first + (last.first - first.first) * progress
            val right = first.last + (last.last - first.last) * progress
            assertTrue(
                abs(frame.first - left) <= TOLERANCE_PX && abs(frame.last - right) <= TOLERANCE_PX,
                "progress $progress: the letters are at $frame, expected $left..$right",
            )
        }
    }

    @Test
    fun aHebrewWordStaysInPlaceWhileItsSizeChanges() = runComposeUiTest {
        checkSizeMove(AnnotatedString("שלום"), TextDirection.Rtl)
    }

    @Test
    fun theColouredLettersOfAHebrewWordStayInPlaceWhileItsSizeChanges() = runComposeUiTest {
        val text = buildAnnotatedString {
            withStyle(SpanStyle(color = Color.Red)) { append("של") }
            append("ום")
        }
        checkSizeMove(text, TextDirection.Rtl) { r, g, _, _ -> r > 127 && g < 64 }
    }

    @Test
    fun theCommaAfterALatinWordStaysOnItsLeftInAHebrewLine() = runComposeUiTest {
        val text = buildAnnotatedString {
            append("abc")
            withStyle(SpanStyle(color = Color.Red)) { append(",") }
        }
        checkSizeMove(text, TextDirection.Rtl) { r, g, _, _ -> r > 127 && g < 64 }
    }

    private companion object {
        const val DURATION_MS = 1000
        const val PAD = 40
        const val TOLERANCE_PX = 3f
    }
}
