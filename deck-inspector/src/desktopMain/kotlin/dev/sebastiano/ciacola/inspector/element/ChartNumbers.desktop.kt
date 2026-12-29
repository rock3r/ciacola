package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.CanonicalJson

/** [value] as the chart data editor shows it, without zeros at the end: `12`, `12.5`. [parseChartNumber] reads it back. */
internal fun chartNumberText(value: Double): String = CanonicalJson.formatShortestDecimal(value)

/**
 * The number in [text], which a person typed or pasted from a spreadsheet, or `null` when it is no number
 * or can mean two numbers.
 *
 * - Spaces around it do not count. It can have one sign in front: `+`, `-` or `−`.
 * - It can have one `%` at its end, or one currency sign at its start or end. They are left out: `12%` is 12.
 * - One point is always the decimal point: `1.234` is a bit more than one, as Studio itself shows it.
 * - With points and commas, the last one is the decimal sign and the other one makes groups of three digits:
 *   `1,234.5` and `1.234,5`. The same point or comma more than once makes groups: `1,234,567`.
 * - One comma is the decimal sign: `12,5`. But `1,234` can be 1234 or 1.234, so it is no number here.
 * - Spaces and apostrophes can make groups of three digits too: `1 234,5`, `1'234.5`.
 * - `5e-4` is a number, because Studio shows a very small one like that.
 */
internal fun parseChartNumber(text: String): Double? {
    var rest = text.trim()
    var sign: Char? = null
    var hasUnit = false
    while (true) {
        val first = rest.firstOrNull() ?: return null
        when {
            sign == null && first in SIGNS -> sign = first
            !hasUnit && first.isCurrencySign() -> hasUnit = true
            else -> break
        }
        rest = rest.drop(1).trimStart()
    }
    if (!hasUnit && (rest.last() == '%' || rest.last().isCurrencySign())) rest = rest.dropLast(1).trimEnd()
    val size = plainDecimal(rest)?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
    return if (sign == null || sign == '+' || size == 0.0) size else -size
}

private const val SIGNS = "+-−"
private val PlainNumber = Regex("""([0-9]+\.?[0-9]*|\.[0-9]+)([eE][+-]?[0-9]+)?""")
private val Digits = Regex("[0-9]+")
private val GroupsOfThree = Regex("""[1-9][0-9]{0,2}([ '’.,])[0-9]{3}(\1[0-9]{3})*""")

private fun Char.isCurrencySign(): Boolean = category == CharCategory.CURRENCY_SYMBOL

/** [text] without a sign as digits with a decimal point, or `null` when it is no number or not a certain one. */
private fun plainDecimal(text: String): String? {
    // Spreadsheets group digits with several kinds of space.
    val number = text.map { if (it.isWhitespace()) ' ' else it }.joinToString("")
    if (PlainNumber.matches(number)) return number
    val points = number.count { it == '.' }
    val commas = number.count { it == ',' }
    val decimalSign = when {
        points > 0 && commas > 0 -> if (number.lastIndexOf('.') > number.lastIndexOf(',')) '.' else ','
        points == 1 -> '.'
        commas == 1 -> ','
        else -> null
    }
    if (decimalSign == null) return wholeDigits(number)
    val whole = number.substringBeforeLast(decimalSign)
    val fraction = number.substringAfterLast(decimalSign)
    if (decimalSign in whole || !Digits.matches(fraction)) return null
    // `1,234`: the comma can make a group or start the decimals.
    if (decimalSign == ',' && GroupsOfThree.matches(number)) return null
    return wholeDigits(whole.ifEmpty { "0" })?.let { "$it.$fraction" }
}

/** The digits of [text], a whole number with or without groups of three, or `null` when it is none. */
private fun wholeDigits(text: String): String? =
    if (Digits.matches(text) || GroupsOfThree.matches(text)) text.filter { it in '0'..'9' } else null

/**
 * Reads the numbers of a pasted block. The other numbers of the block say what `1,234` means: next to `0.5`
 * the comma makes a group, and next to `0,5` it is the decimal sign and a point makes the group. When no
 * number says it, the comma makes a group, as in English spreadsheets.
 */
internal class PastedNumbers(cells: List<List<String>>) {
    /** The sign that makes groups in this block, or `null` when its numbers do not agree. */
    private val groupSign: Char? = cells.flatten().mapNotNull(::groupSignIn).distinct().let { if (it.isEmpty()) ',' else it.singleOrNull() }

    fun parse(text: String): Double? {
        val sign = groupSign ?: return parseChartNumber(text)
        return parseChartNumber(if (OneGroup.matches(digitsAndSigns(text)) && sign in text) text.replace(sign.toString(), "") else text)
    }

    private fun groupSignIn(text: String): Char? {
        val number = digitsAndSigns(text)
        val last = number.lastOrNull { it == '.' || it == ',' }
        // Not every text with a point or a comma is a number, and `1.234` can be read in two ways.
        if (last == null || OneGroup.matches(number) || parseChartNumber(text) == null) return null
        val isGroup = number.count { it == last } > 1
        return if (isGroup) last else if (last == '.') ',' else '.'
    }

    private fun digitsAndSigns(text: String): String = text.filter { it in '0'..'9' || it == '.' || it == ',' }

    private companion object {
        val OneGroup = Regex("[1-9][0-9]{0,2}[.,][0-9]{3}")
    }
}
