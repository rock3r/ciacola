package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.MarkGeometry
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.effects.v2.BuildEffects
import dev.sebastiano.ciacola.effects.v2.EffectArgs
import dev.sebastiano.ciacola.effects.v2.EffectBuildKind
import dev.sebastiano.ciacola.effects.v2.PathTrimState
import dev.sebastiano.ciacola.text.v2.MagicTextV2TestSupport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** Mark rectangles come from the real text layout, and the pen effects ink them in order. */
class MarkLayoutTest {

    private fun layout(text: String, width: Int): TextLayoutResult {
        MagicTextV2TestSupport.ensureComposeRegistered()
        val measurer = TextMeasurer(createFontFamilyResolver(), Density(1f, 1f), LayoutDirection.Ltr, cacheSize = 0)
        return measurer.measure(text, TextStyle(fontSize = 40.sp), constraints = Constraints(maxWidth = width))
    }

    @Test
    fun `a range across a wrap gives one rectangle per line, on the glyphs`() {
        val text = "Highlight the words that wrap onto the next line"
        val layout = layout(text, width = 420)
        assertTrue(layout.lineCount >= 2, "the text wraps")
        val metrics = LayoutMarkMetrics(layout)
        val range = 0 until text.length
        val lines = MarkGeometry.lines(metrics, range)
        assertEquals(layout.lineCount, lines.size)
        for ((i, line) in lines.withIndex()) {
            assertEquals(layout.getLineTop(i), line.top)
            assertEquals(layout.getLineBottom(i), line.bottom)
            assertEquals(layout.getLineBaseline(i), line.baseline)
            // The rectangle spans the first and last visible glyph of the line, not the layout width.
            val start = layout.getLineStart(i)
            val end = layout.getLineEnd(i, visibleEnd = true)
            assertEquals(layout.getBoundingBox(start).left, line.left, 0.5f)
            assertEquals(layout.getBoundingBox(end - 1).right, line.right, 0.5f)
            assertTrue(line.right <= 420f + 0.5f)
        }
        // A range inside the second line covers only that word.
        val word = "next"
        val at = text.indexOf(word)
        val wordLines = MarkGeometry.lines(metrics, at until at + word.length)
        assertEquals(1, wordLines.size)
        assertEquals(layout.getBoundingBox(at).left, wordLines.single().left, 0.5f)
        assertEquals(layout.getBoundingBox(at + word.length - 1).right, wordLines.single().right, 0.5f)
    }

    @Test
    fun `a mark knows the direction of its letters`() {
        fun direction(text: String, marked: String): Boolean {
            val at = text.indexOf(marked)
            return MarkGeometry.lines(LayoutMarkMetrics(layout(text, width = 2000)), at until at + marked.length).single().isRightToLeft
        }
        val hebrew = "\u05E9\u05DC\u05D5\u05DD"
        assertTrue(direction(hebrew, hebrew), "a text in Hebrew")
        assertTrue(direction("word $hebrew", hebrew), "a Hebrew word in a text in English")
        assertTrue(!direction("word $hebrew", "word"), "an English word beside it")
    }

    @Test
    fun `a marked word knows its size on its line`() {
        fun share(textSize: Int, wordSize: Int, marked: String): Float {
            MagicTextV2TestSupport.ensureComposeRegistered()
            val measurer = TextMeasurer(createFontFamilyResolver(), Density(1f, 1f), LayoutDirection.Ltr, cacheSize = 0)
            val text = buildAnnotatedString {
                append("text ")
                withStyle(SpanStyle(fontSize = wordSize.sp)) { append("word") }
            }
            val metrics = LayoutMarkMetrics(measurer.measure(text, TextStyle(fontSize = textSize.sp)))
            val at = text.text.indexOf(marked)
            return MarkGeometry.lines(metrics, at until at + marked.length).single().sizeShare
        }
        assertEquals(0.25f, share(textSize = 200, wordSize = 50, marked = "word"), "a small word")
        assertEquals(1f, share(textSize = 200, wordSize = 50, marked = "text"), "the text beside it")
        assertEquals(1f, share(textSize = 50, wordSize = 200, marked = "word"), "a large word")
        assertEquals(0.25f, share(textSize = 50, wordSize = 200, marked = "text"), "the text beside it")
        assertEquals(1f, share(textSize = 200, wordSize = 50, marked = "text word"), "both")
    }

    @Test
    fun `draw inks forward at a constant pen speed and erase clears from the start`() {
        val draw = { p: Float -> BuildEffects.evaluatePath(BuildEffects.DRAW, EffectBuildKind.Enter, p) }
        assertEquals(PathTrimState.Empty, draw(0f))
        for (step in 1..10) {
            val p = step / 10f
            val trim = draw(p)
            assertEquals(0f, trim.startFraction)
            assertEquals(p, trim.endFraction, 1e-5f)
        }
        val erase = { p: Float -> BuildEffects.evaluatePath(BuildEffects.ERASE, EffectBuildKind.Exit, p) }
        assertEquals(PathTrimState(startFraction = 0f, endFraction = 1f), erase(0f))
        assertEquals(0.3f, erase(0.3f).startFraction, 1e-5f)
        assertEquals(1f, erase(0.3f).endFraction)
        assertEquals(PathTrimState.Empty, erase(1f))
        // Backward runs the other way.
        val back = BuildEffects.evaluatePath(BuildEffects.DRAW, EffectBuildKind.Enter, 0.25f, EffectArgs(mapOf("direction" to "backward")))
        assertEquals(0.75f, back.startFraction, 1e-5f)
        assertEquals(1f, back.endFraction)
    }

    @Test
    fun `a text that a change build moves a mark to also reports its glyphs`() {
        val slide = SlideSpec(
            id = "s",
            nodes = listOf(
                NodeSpec(
                    id = "m",
                    mark = MarkPayload(anchor = "a"),
                    builds = listOf(
                        Build.Change(
                            beat = 1,
                            set = buildJsonObject {
                                put("mark", buildJsonObject { put("anchor", JsonPrimitive("b")) })
                            },
                        ),
                    ),
                ),
            ),
        )
        assertEquals(setOf("a", "b"), markAnchorIds(slide))
    }

    @Test
    fun `an underline raised above the baseline keeps its stroke inside the mark bounds`() {
        val thickness = 0.1f
        for (offset in listOf(-1f, -0.5f, 0f, 0.12f, 1f, 2f)) {
            val overhang = markOverhang(MarkStyles.UNDERLINE, extent = 1f, thickness = thickness, offset = offset)
            // In line heights from the line's top. The baseline lies between the top (0) and the
            // bottom (1), so check the stroke's top with the baseline at the top and its bottom with
            // the baseline at the bottom.
            val strokeTop = 0f + offset - thickness / 2f
            val strokeBottom = 1f + offset + thickness / 2f
            assertTrue(strokeTop >= -overhang, "offset $offset: stroke top $strokeTop above the bounds (overhang $overhang)")
            assertTrue(strokeBottom <= 1f + overhang, "offset $offset: stroke bottom $strokeBottom below the bounds (overhang $overhang)")
        }
    }
}
