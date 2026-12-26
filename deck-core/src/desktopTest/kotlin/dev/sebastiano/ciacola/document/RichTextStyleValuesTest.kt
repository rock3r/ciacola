package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.fonts.DrawnFontWeights
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What the text style's own font, size and colour do in a block that sets others ([TextRoleBase.styleFont]). */
class RichTextStyleValuesTest {

    private val role = TextRoleBase(font = "Sans", styleFont = "Sans", styleSize = 90.0, styleColor = "accent")
    private val text = TextPayload(value = RichTextValue.Plain("Hello world"), font = "Thin", size = 48.0, color = "danger")

    @Test
    fun `a value that is not known leaves the words as they are`() {
        assertEquals(text, RichTextFormatEdits.applyToRange(text, 0, 5, TextFormat.Font(null), role.copy(styleFont = null)))
    }

    @Test
    fun `a style value equal to the block's is not written`() {
        val same = text.copy(size = 90.0)
        assertEquals(same, RichTextFormatEdits.applyToRange(same, 0, 5, TextFormat.Size(null), role))
    }

    @Test
    fun `bold for the text typed next follows the font of the style`() {
        val fonts = DrawnFontWeights { font, weight, _, _ -> if (font == "Thin") 400 else weight }
        val drawn = role.copy(fonts = fonts)
        val inBlockFont = RichTextFormatEdits.typedAt(text, 5, font = null, italic = null, role = drawn)
        assertFalse(RichTextFormatEdits.canToggle(inBlockFont, 0, 0, TextFormatToggle.Bold, drawn))
        val inStyleFont = RichTextFormatEdits.typedAt(text, 5, TextFormat.Font(null), italic = null, role = drawn)
        assertTrue(RichTextFormatEdits.canToggle(inStyleFont, 0, 0, TextFormatToggle.Bold, drawn))
    }
}
