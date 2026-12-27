package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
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
import dev.bnorm.storyboard.text.magic.MorphBy
import dev.sebastiano.ciacola.effects.v2.CurveV2
import dev.sebastiano.ciacola.text.v2.MagicTextV2Drawing.drawMorphFrame
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A size-change move scales one large layout. A letter with a size of its own does not follow the size
 * of the text, so a word with such a letter needs the layouts of both ends.
 */
@OptIn(ExperimentalTestApi::class)
class MixedSizeMorphTest {

    private class Fixture(from: StyledTextV2, to: StyledTextV2, by: MorphBy) {
        val density = Density(1f)
        val config = MagicTextV2Config(fontResolver = MagicTextV2TestSupport.createBundledFontResolver())
        val morph = TextContentV2.Morph(
            from,
            to,
            by,
            schedule = PieceScheduleV2(totalDurationMs = DURATION_MS, slots = emptyMap()),
            elapsedMs = 0f,
            moveCurve = CurveV2.Linear,
        )
        val plan = MagicTextV2Renderer().planMorph(morph, MagicTextV2TestSupport.createMeasurer(density), density, config = config)
        private val fromLayout = plan.fromPartition.wholeLayout
        private val toLayout = plan.toPartition.wholeLayout
        val w = maxOf(fromLayout.size.width, toLayout.size.width) + PAD * 2
        val h = maxOf(fromLayout.size.height, toLayout.size.height) + PAD * 2

        private fun render(block: DrawScope.() -> Unit): ByteArray =
            MagicTextV2TestSupport.renderCanvasToRgba(w, h, density) {
                drawContext.transform.translate(PAD.toFloat(), PAD.toFloat())
                block()
            }

        fun rest(atEnd: Boolean): ByteArray = render { drawText(if (atEnd) toLayout else fromLayout) }

        fun frame(progress: Float): ByteArray =
            render { drawMorphFrame(plan, morph.copy(elapsedMs = progress * DURATION_MS), config) }

        /** Left, top, right and bottom of the pixels with at least half coverage. */
        fun inkBox(rgba: ByteArray): List<Int> {
            val inked = (0 until w * h).filter { (rgba[it * 4 + 3].toInt() and 0xFF) > 128 }
            assertTrue(inked.isNotEmpty(), "the frame must show text")
            return listOf(inked.minOf { it % w }, inked.first() / w, inked.maxOf { it % w }, inked.last() / w)
        }
    }

    private fun label(sizeSp: Int, text: AnnotatedString, shadow: Shadow? = null): StyledTextV2 {
        val style = TextStyle(color = Color.White, fontSize = sizeSp.sp, shadow = shadow)
        return StyledTextV2(text, MagicTextV2TestSupport.createBundledFontResolver().resolveTextStyle("Inter", style), maxWidthPx = 4000)
    }

    private fun smallLast(size: TextUnit, decoration: TextDecoration? = null) = buildAnnotatedString {
        append("99")
        withStyle(SpanStyle(fontSize = size)) { append("%") }
        if (decoration != null) addStyle(SpanStyle(textDecoration = decoration), 0, 3)
    }

    /** A first letter larger than both sizes of the text, so it always sets the height of the line. */
    private fun bigFirst() = buildAnnotatedString {
        withStyle(SpanStyle(fontSize = 240.sp)) { append("H") }
        append("40")
    }

    private fun checkEnds(where: String, text: AnnotatedString, shadow: Shadow? = null, by: MorphBy = MorphBy.Word, check: (Fixture) -> Unit = {}) {
        for ((startSp, endSp) in SIZES) {
            val fixture = Fixture(label(startSp, text, shadow), label(endSp, text, shadow), by)
            assertFalse(fixture.plan.wholeParagraphCrossFade, "$where: the text must move in pieces")
            check(fixture)
            for ((progress, atEnd) in listOf(0f to false, 0.001f to false, 0.999f to true, 1f to true)) {
                val rest = fixture.inkBox(fixture.rest(atEnd))
                val frame = fixture.inkBox(fixture.frame(progress))
                for (i in rest.indices) {
                    assertTrue(
                        abs(rest[i] - frame[i]) <= TOLERANCE_PX,
                        "$where, $startSp to $endSp at $progress: the ink is at $frame, and at rest at $rest",
                    )
                }
            }
        }
    }

    private fun checkFades(fixture: Fixture, outlines: Boolean) {
        val group = fixture.plan.groups.single()
        val asset = assertNotNull(group.sizeMorphAsset)
        assertTrue(group.styleChanged, "the word must fade between its two ends")
        assertNotNull(asset.toLargeLayout)
        assertEquals(outlines, asset.fromVectorRuns != null, "the fixture must use the expected drawing path")
        assertEquals(outlines, asset.toVectorRuns != null, "the fixture must use the expected drawing path")
    }

    @Test
    fun aSmallLetterEndsAtItsOwnSize() = runComposeUiTest {
        checkEnds("small letter", smallLast(48.sp)) { checkFades(it, outlines = true) }
    }

    @Test
    fun aBigLetterEndsAtItsOwnSize() = runComposeUiTest {
        checkEnds("big letter", bigFirst()) { checkFades(it, outlines = true) }
    }

    /** A shadow has no outline, so the text draws from its layouts. */
    @Test
    fun textWithoutOutlinesEndsAtItsOwnSizes() = runComposeUiTest {
        // Faint enough to stay below half coverage, so only the letters count.
        val shadow = Shadow(Color.Black.copy(alpha = 0.2f), Offset(2f, 2f), 3f)
        checkEnds("small letter with a shadow", smallLast(48.sp), shadow) { checkFades(it, outlines = false) }
        checkEnds("big letter with a shadow", bigFirst(), shadow) { checkFades(it, outlines = false) }
    }

    @Test
    fun anUnderlinedWordEndsAtItsOwnSizes() = runComposeUiTest {
        checkEnds("underlined", smallLast(48.sp, TextDecoration.Underline)) { checkFades(it, outlines = true) }
    }

    @Test
    fun aMorphByCharacterEndsAtItsOwnSizes() = runComposeUiTest {
        checkEnds("by character", smallLast(48.sp), by = MorphBy.Character)
        checkEnds("by character, big letter", bigFirst(), by = MorphBy.Character)
    }

    @Test
    fun textWithoutSizesOfItsOwnDoesNotFade() = runComposeUiTest {
        val coloured = buildAnnotatedString {
            append("99")
            withStyle(SpanStyle(color = Color.Red)) { append("%") }
        }
        for (text in listOf(AnnotatedString("99%"), coloured)) checkOneLayout(text)
    }

    /** A size in em follows the size of the text, so both ends have the same proportions. */
    @Test
    fun aRelativeSizeDoesNotFade() = runComposeUiTest { checkOneLayout(smallLast(0.5.em)) }

    private fun checkOneLayout(text: AnnotatedString) {
        for ((startSp, endSp) in SIZES) {
            val group = Fixture(label(startSp, text), label(endSp, text), MorphBy.Word).plan.groups.single()
            assertTrue(group.sizeChanged, "the fixture must change its size")
            assertFalse(group.styleChanged, "$startSp to $endSp: one layout shows both ends, so nothing may fade")
            assertNull(assertNotNull(group.sizeMorphAsset).toLargeLayout)
        }
    }

    private companion object {
        val SIZES = listOf(100 to 200, 200 to 100)
        const val DURATION_MS = 1000
        const val PAD = 40

        /** Outlines and text at rest round their edges differently, and more so on another platform. */
        const val TOLERANCE_PX = 4
    }
}
