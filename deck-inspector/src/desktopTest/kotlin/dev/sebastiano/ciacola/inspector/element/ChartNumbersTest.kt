package dev.sebastiano.ciacola.inspector.element

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Which texts the chart data editor takes as a number, and how it shows one. */
class ChartNumbersTest {
    private fun assertNumber(expected: Double, vararg texts: String) {
        for (text in texts) assertEquals(expected, parseChartNumber(text), "'$text'")
    }

    private fun assertNoNumber(vararg texts: String) {
        for (text in texts) assertNull(parseChartNumber(text), "'$text'")
    }

    @Test
    fun `a number shows short and reads back the same`() {
        assertEquals("12", chartNumberText(12.0))
        assertEquals("12.5", chartNumberText(12.50))
        assertEquals("0", chartNumberText(-0.0))
        for (value in listOf(0.0, 12.0, -12.5, 1.234, 1.0 / 3.0, 5e-4, -1.25e-7, 123_456_789.0, 3e20, Double.MAX_VALUE)) {
            assertEquals(value, parseChartNumber(chartNumberText(value)))
        }
    }

    @Test
    fun `plain numbers take spaces around them and one sign`() {
        assertNumber(12.0, "12", " 12 ", "\u00a012", "+12", "12.", "12.0", "012")
        assertNumber(0.5, ".5", "0.5", "0,5", ",5")
        assertNumber(-5.0, "-5", "\u22125", "- 5")
        assertNoNumber("--5", "+-5", "5-", "-", "")
    }

    @Test
    fun `one percent sign or currency sign is left out`() {
        assertNumber(12.0, "12%", "12 %", "€12", "€ 12", "12 €", "$12", "12£")
        assertNumber(-12.0, "-€12", "€-12", "-12%")
        assertNoNumber("%", "€", "%12", "€12%", "€€12", "12%%")
    }

    @Test
    fun `one point is always the decimal point`() {
        assertNumber(1.234, "1.234")
        assertNumber(12.5, "12.50")
    }

    @Test
    fun `one comma is the decimal sign, but not where it can also make a group`() {
        assertNumber(12.5, "12,5")
        assertNumber(1.2345, "1,2345")
        assertNumber(0.123, "0,123")
        assertNumber(1234.567, "1234,567")
        assertNoNumber("1,234", "12,345", "-123,456", "12,")
    }

    @Test
    fun `with points and commas the last one is the decimal sign`() {
        assertNumber(1234.5, "1,234.5", "1.234,5")
        assertNumber(1234567.25, "1,234,567.25", "1.234.567,25")
        assertNoNumber("12,34.5", "1,234.5,6", "1.2,3.4", "1,,234.5")
    }

    @Test
    fun `groups of three digits`() {
        assertNumber(1234567.0, "1,234,567", "1.234.567", "1 234 567", "1\u202f234\u202f567", "1'234'567", "1’234’567")
        assertNumber(1234.5, "1 234,5", "1 234.5", "1'234.5")
        assertNumber(1234.567, "1 234,567")
        assertNoNumber("12 34", "1,23,456", "1 234,567 890", "1,234 567")
    }

    @Test
    fun `other texts are no number`() {
        assertNoNumber("abc", "12 apples", "NaN", "Infinity", "1e999", "1f", "0x10", "1/2", "12:30", "(12)")
        assertNumber(1500.0, "1.5e3", "1.5E+3")
    }

    @Test
    fun `the numbers of a pasted block say what one comma or point means`() {
        fun parse(vararg block: String) = PastedNumbers(listOf(block.toList())).let { numbers -> block.map(numbers::parse) }
        assertEquals(listOf<Double?>(1234.0, -12345.0, 7.0), parse("1,234", "-12,345", "7"))
        assertEquals(listOf<Double?>(1234.0, 0.5, null), parse("$1,234", "0.5", "Total"))
        assertEquals(listOf<Double?>(1234.0, 0.5), parse("1.234", "0,5"))
        assertEquals(listOf<Double?>(1234.0, 1234567.0), parse("1.234 €", "1.234.567"))
        assertEquals(listOf<Double?>(1.234, 1234567.0), parse("1.234", "1,234,567"))
        assertEquals(listOf<Double?>(null, 0.5, 0.5), parse("1,234", "0.5", "0,5"), "the block does not agree")
        assertEquals(listOf<Double?>(1.234, null), parse("1.234", "1.2.2026"), "a date says nothing")
    }
}
