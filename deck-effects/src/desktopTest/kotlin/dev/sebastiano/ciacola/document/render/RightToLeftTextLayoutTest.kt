package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Density
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.text.v2.MagicTextV2TestSupport
import dev.sebastiano.ciacola.text.v2.StyledTextV2
import dev.sebastiano.ciacola.text.v2.TwoConditionPartitioner
import dev.sebastiano.ciacola.theme.DeckThemes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Text that starts with Hebrew or Arabic reads from right to left, on the side that its alignment names. */
class RightToLeftTextLayoutTest {

    private val density = Density(1f)

    private fun styled(text: String, align: String? = null): StyledTextV2 {
        val theme = DeckThemes.stageDark()
        return buildStyledTextV2(
            payload = TextPayload(value = RichTextValue.Plain(text), font = "Assistant", size = 60.0, align = align),
            theme = theme,
            themeTypography = emptyMap(),
            colorResolver = DocumentColorResolver(themeSpec = null, baseTheme = theme, slidePaletteSpec = null),
            fontResolver = MagicTextV2TestSupport.createAllBundledFontResolver(),
            density = density,
            maxWidthPx = WIDTH,
            minWidthPx = WIDTH,
            disableLigatures = false,
        )
    }

    private fun layout(text: String, align: String? = null): TextLayoutResult =
        TwoConditionPartitioner.measureWholeParagraph(styled(text, align), MagicTextV2TestSupport.createMeasurer(density))

    @Test
    fun theFinalPunctuationOfHebrewAndArabicIsAtTheLeftEnd() {
        for (text in listOf("שלום עולם!", "مرحبا بالعالم!", "42 שלום!")) {
            val layout = layout(text)
            assertEquals(ResolvedTextDirection.Rtl, layout.getParagraphDirection(0), text)
            val mark = layout.getBoundingBox(text.lastIndex)
            val others = text.indices.filter { it != text.lastIndex && !text[it].isWhitespace() }
            assertTrue(others.all { mark.left < layout.getBoundingBox(it).left }, "the mark of $text is at its left end")
        }
    }

    @Test
    fun latinAfterHebrewIsToTheLeftOfIt() {
        val text = "שלום abc"
        val layout = layout(text)
        assertTrue(layout.getBoundingBox(text.indexOf('a')).right <= layout.getBoundingBox(3).left)
    }

    @Test
    fun hebrewStaysOnTheSideItIsAlignedTo() {
        for (align in listOf(null, "start", "end", "center")) {
            val hebrew = layout("שלום", align)
            val left = hebrew.getLineLeft(0)
            val right = WIDTH - hebrew.getLineRight(0)
            when (align) {
                "end" -> assertTrue(right < 1f && left > 100f, "$align: $left, $right")
                "center" -> assertEquals(left, right, 1f)
                else -> assertTrue(left < 1f && right > 100f, "$align: $left, $right")
            }
        }
    }

    @Test
    fun textThatStartsWithLatinIsUnchanged() {
        for (text in listOf("abc שלום", "42", "")) {
            val style = styled(text, "end").style
            assertEquals(TextDirection.Unspecified, style.textDirection, text)
            assertEquals(TextAlign.End, style.textAlign, text)
        }
    }

    private companion object {
        const val WIDTH = 1200
    }
}
