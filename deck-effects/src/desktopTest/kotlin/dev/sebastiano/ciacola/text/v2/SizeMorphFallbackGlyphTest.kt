package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import dev.bnorm.storyboard.text.magic.MorphBy as MagicMorphBy
import dev.sebastiano.ciacola.effects.v2.CurveV2
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A size-change move draws glyph outlines of the text's own face. A character that face lacks comes
 * from a fallback face, whose glyph ids name other shapes in the text's face, so its word must draw
 * from its laid-out text instead.
 */
@OptIn(ExperimentalTestApi::class)
class SizeMorphFallbackGlyphTest {

    @Test
    fun wordsWithCharactersTheFaceLacksAreNotDrawnAsItsOutlines() = runComposeUiTest {
        // Neither Inter nor the emoji face has these: a star, an arrow, a Thai and a Japanese letter.
        val drawnAsOutlines = listOf("\u2726", "\u279C", "\u0E44", "\u3042").filter { missing ->
            val assets = sizeMoves("Idea$missing talk").filterKeys { missing in it }
            assertTrue(assets.isNotEmpty(), "the word with ${codePoint(missing)} must move and change size")
            assets.values.any { it.fromVectorRuns != null }
        }
        assertEquals(emptyList(), drawnAsOutlines.map(::codePoint), "characters Inter lacks, drawn as Inter outlines")
    }

    @Test
    fun wordsTheFaceCoversStayOutlines() = runComposeUiTest {
        val assets = sizeMoves("Idea talk")
        assertEquals(setOf("Idea", "talk"), assets.keys)
        assertTrue(assets.values.all { it.fromVectorRuns?.isNotEmpty() == true })
    }

    /** The size-change assets of [text] growing from 22sp to 56sp in Inter, by moved text. */
    private fun sizeMoves(text: String): Map<String, SizeMorphAsset> {
        val resolver = MagicTextV2TestSupport.createBundledFontResolver()
        val density = Density(2f)
        val small = resolver.resolveTextStyle("Inter", TextStyle(color = Color.White, fontSize = 22.sp))
        val large = resolver.resolveTextStyle("Inter", TextStyle(color = Color.White, fontSize = 56.sp))
        val morph = TextContentV2.Morph(
            StyledTextV2(AnnotatedString(text), small, maxWidthPx = 4000),
            StyledTextV2(AnnotatedString(text), large, maxWidthPx = 4000),
            MagicMorphBy.Word,
            schedule = PieceScheduleV2(totalDurationMs = 800, slots = emptyMap()),
            elapsedMs = 0f,
            moveCurve = CurveV2.Linear,
        )
        val plan = MagicTextV2Renderer().planMorph(
            morph,
            MagicTextV2TestSupport.createMeasurer(density),
            density,
            config = MagicTextV2Config(fontResolver = resolver),
        )
        return plan.groups.mapNotNull { group ->
            group.sizeMorphAsset?.let { group.sourcePieces.single().layout.layoutInput.text.text to it }
        }.toMap()
    }

    private fun codePoint(text: String): String = "U+%04X".format(text.codePointAt(0))
}
