package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.fonts.DrawnFontWeights
import dev.sebastiano.ciacola.core.fonts.FontAxes
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Bold in fonts that do not have every weight: it follows what is drawn and changes only words that can change. */
class RichTextFontBoldTest {

    /** Weights that each font has. Only `Variable` has a `wght` axis. */
    private val weights = mapOf("Variable" to 300..900, "Regular" to 400..400, "Medium" to 400..500, "Black" to 800..900)

    private val fonts = DrawnFontWeights { font, weight, axes, _ ->
        val range = weights.getValue(checkNotNull(font))
        (axes[FontAxes.WEIGHT]?.roundToInt()?.takeIf { font == "Variable" } ?: weight).coerceIn(range)
    }
    private val role = TextRoleBase(font = "Variable", fonts = fonts)

    private fun state(text: TextPayload, start: Int = 0, end: Int = text.value.plainText.length) =
        RichTextFormatEdits.stateOf(text, start, end, TextFormatToggle.Bold, role)

    private fun canBold(text: TextPayload, start: Int = 0, end: Int = text.value.plainText.length) =
        RichTextFormatEdits.canToggle(text, start, end, TextFormatToggle.Bold, role)

    private fun press(text: TextPayload, start: Int = 0, end: Int = text.value.plainText.length) =
        RichTextFormatEdits.applyToRange(text, start, end, RichTextFormatEdits.toggled(text, start, end, TextFormatToggle.Bold, role), role)

    @Test
    fun `text in a font without a bold is not bold and bold leaves it alone`() {
        val plain = RichTextValue.Plain("Hello")
        val cases = listOf(
            TextPayload(value = plain, font = "Regular"),
            TextPayload(value = plain, font = "Regular", weight = 700),
            TextPayload(value = plain, font = "Regular", axes = mapOf("wght" to 700.0)),
            TextPayload(value = plain, font = "Medium", weight = 700),
        )
        for (text in cases) {
            assertEquals(FormatState.Off, state(text), "$text")
            assertFalse(canBold(text), "$text")
            assertEquals(text, press(text))
        }
    }

    @Test
    fun `text in a font that is always bold is bold and stays so`() {
        val text = TextPayload(value = RichTextValue.Plain("Hello"), font = "Black")
        assertEquals(FormatState.On, state(text))
        assertFalse(canBold(text))
        assertEquals(text, press(text))
    }

    @Test
    fun `over words in several fonts only the ones that can change count and change`() {
        val fixed = TextRun(text = "Hello ", font = "Regular", weight = 700)
        val text = TextPayload(value = RichTextValue.Runs(listOf(fixed, TextRun(text = "world"))))
        assertTrue(canBold(text))
        assertEquals(FormatState.Off, state(text))
        val bold = press(text)
        assertEquals(RichTextValue.Runs(listOf(fixed, TextRun(text = "world", weight = 700))), bold.value)
        assertEquals(null, bold.weight, "the block keeps its weight, which the fixed word could inherit")
        assertEquals(FormatState.On, state(bold))
        assertEquals(text, press(bold), "bold can be turned off again")
    }

    @Test
    fun `a word in another font is bold at the weight that it is drawn at`() {
        val block = TextPayload(value = RichTextValue.Runs(listOf(TextRun(text = "Hello "), TextRun(text = "world", font = "Variable"))), font = "Regular")
        // The word takes the drawn weight of the block, but its font does have the axis that the block's font lacks.
        assertEquals(FormatState.Off, state(block.copy(weight = 700), 6, 11))
        val axis = block.copy(axes = mapOf("wght" to 700.0))
        assertEquals(FormatState.On, state(axis, 6, 11))
        for (text in listOf(block, block.copy(weight = 700), axis)) {
            val before = state(text, 6, 11)
            val once = press(text, 6, 11)
            assertTrue(state(once, 6, 11) != before, "a press changes the word in $text")
            assertEquals(before, state(press(once, 6, 11), 6, 11), "and a second one changes it back in $text")
            assertTrue(state(press(text)) != state(text), "a press on the whole text changes it too in $text")
        }
    }

    @Test
    fun `words can be bold in a text whose own font has no bold`() {
        val words = listOf(TextRun(text = "Hello ", font = "Variable"), TextRun(text = "world", font = "Variable", italic = true))
        val bold = press(TextPayload(value = RichTextValue.Runs(words), font = "Regular"))
        assertEquals(FormatState.On, state(bold))
    }

    @Test
    fun `a word that is not bold stays so when the text gets a font that has a bold`() {
        val words = listOf(TextRun(text = "Hello "), TextRun(text = "world", font = "Variable", weight = 700))
        val regular = press(TextPayload(value = RichTextValue.Runs(words), font = "Regular", weight = 700), 6, 11)
        assertEquals(FormatState.Off, state(regular, 6, 11))
        val restyled = RichTextFormatEdits.applyToBlock(regular, TextFormat.Font("Variable"), role)
        assertEquals(FormatState.On, state(restyled, 0, 6), "the text asks for bold, and now its font has one")
        assertEquals(FormatState.Off, state(restyled, 6, 11))
    }
}
