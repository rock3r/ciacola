package dev.sebastiano.ciacola.inspector.insights

/** Closing characters accepted for each opening quote character. */
private val QUOTE_PAIRS: Map<Char, Set<Char>> = mapOf(
    '"' to setOf('"'),
    '\'' to setOf('\''),
    '“' to setOf('”', '“'), // “ … ” (or “ … “ from some editors)
    '”' to setOf('”'), // ” … ”
    '‘' to setOf('’', '‘'), // ‘ … ’
    '’' to setOf('’'), // ’ … ’
)

/**
 * Cleans a value pasted into an Insights settings field (endpoint, model, or API key reference).
 *
 * It trims whitespace, removes one run of surrounding backticks (`` `x` `` or ```` ```x``` ````),
 * and removes one matching pair of surrounding straight or curly quotes. Password managers and
 * chat apps often add these when a reference such as `op://Vault/Item/field` is copied.
 * Quotes inside the value are kept.
 */
fun normalizeInsightsFieldInput(raw: String): String {
    var value = stripBackticks(raw.trim())
    value = stripQuotePair(value)
    // A quoted value may also have been wrapped in backticks, or the other way around.
    return stripBackticks(value)
}

private fun stripBackticks(value: String): String {
    val ticks = value.takeWhile { it == '`' }.length
    if (ticks == 0 || value.length <= ticks * 2) return value
    val closing = value.takeLastWhile { it == '`' }.length
    if (closing != ticks) return value
    return value.substring(ticks, value.length - ticks).trim()
}

private fun stripQuotePair(value: String): String {
    if (value.length < 2) return value
    val closers = QUOTE_PAIRS[value.first()] ?: return value
    if (value.last() !in closers) return value
    return value.substring(1, value.length - 1).trim()
}
