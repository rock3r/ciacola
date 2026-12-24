package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.effects.v2.CurveV2
import dev.sebastiano.ciacola.effects.v2.EffectArgs
import dev.sebastiano.ciacola.effects.v2.EffectBuildKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Letter-spaced text whose width is a whole number of pixels. The paragraph moves such text right by
 * half a space when nothing is left of its width.
 */
@OptIn(ExperimentalTestApi::class)
class TrackedPieceLayoutTest {

    // Not named `density`: that name is the density of the test window inside `runComposeUiTest`.
    private val deckDensity = Density(2f)
    private val resolver by lazy { MagicTextV2TestSupport.createBundledFontResolver() }

    /**
     * A size at which "LL" is moved. "L" in Inter is 36 px wide at 32 sp, but letter widths differ a
     * little between systems. If no size moves it, the tests still check the places of the letters.
     */
    private val style by lazy {
        (listOf(32) + (16..72)).map(::styleOf).firstOrNull { measure(AnnotatedString("LL"), it).getLineLeft(0) > 0f } ?: styleOf(32)
    }

    private fun styleOf(sizeSp: Int): TextStyle =
        resolver.resolveTextStyle("Inter", TextStyle(color = Color.White, fontSize = sizeSp.sp, letterSpacing = 6.sp))

    private fun measure(text: AnnotatedString, style: TextStyle) =
        MagicTextV2TestSupport.createMeasurer(deckDensity).measure(text, style, softWrap = false, maxLines = 1)

    private fun pieces(text: String, granularity: PartitionGranularity): AdmittedPartition {
        val build = TextContentV2.Build(
            content = StyledTextV2(AnnotatedString(text), style, maxWidthPx = 4000, minWidthPx = 4000),
            granularity = granularity,
            effect = EffectCallV2("fade", EffectBuildKind.Enter, EffectArgs.Empty, CurveV2.Linear),
            schedule = PieceScheduleV2(totalDurationMs = 1000, slots = emptyMap()),
            elapsedMs = 0f,
        )
        val config = MagicTextV2Config(fontResolver = resolver)
        return MagicTextV2Renderer().planBuild(build, MagicTextV2TestSupport.createMeasurer(deckDensity), deckDensity, config = config).partition
    }

    private fun assertPieces(text: String, granularity: PartitionGranularity, expected: List<String>) {
        val partition = pieces(text, granularity)
        assertTrue(partition.admitted, "'$text' must be drawn in pieces: ${partition.refusalReason}")
        assertEquals(expected, partition.pieces.map { it.layout.layoutInput.text.text.trim() }, "the pieces of '$text'")
        for (piece in partition.pieces) {
            val whole = partition.wholeLayout.getBoundingBox(piece.start).left
            assertEquals(whole, piece.originX + piece.layout.getBoundingBox(0).left, 0.05f, "the place of piece ${piece.index} of '$text'")
        }
    }

    @Test
    fun aWordOfWholeWidthIsAPiece() = runComposeUiTest { assertPieces("LL", PartitionGranularity.Word, listOf("LL")) }

    @Test
    fun theWordsStaySeparate() = runComposeUiTest { assertPieces("MM LL MM", PartitionGranularity.Word, listOf("MM", "LL", "MM")) }

    @Test
    fun theLettersStaySeparate() = runComposeUiTest {
        assertPieces("MILL", PartitionGranularity.Character, listOf("M", "I", "L", "L"))
    }

    /** The outlines of a size change are built in one run per style. */
    @Test
    fun theOutlinesOfTwoStylesKeepTheirDistance() = runComposeUiTest {
        val text = buildAnnotatedString {
            append("LL")
            addStyle(SpanStyle(color = Color.Red), 1, 2)
        }
        val layout = measure(text, style)
        val runs = assertNotNull(VectorGlyphOutlineBuilder.buildRuns(text, style, layout, isRtl = false, deckDensity, resolver))
        assertEquals(2, runs.size)
        val atRest = layout.getBoundingBox(1).left - layout.getBoundingBox(0).left
        assertEquals(atRest, runs[1].glyphs.single().x - runs[0].glyphs.single().x, 0.05f)
    }
}
