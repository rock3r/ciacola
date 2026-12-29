package dev.sebastiano.ciacola.syntax.antlr.shell

import org.antlr.v4.kotlinruntime.CharStream
import org.antlr.v4.kotlinruntime.IntStream

/**
 * One open `${...}`.
 *
 * Inside double quotes or a heredoc, the shell reads `'` in a default word as a plain character, as
 * in `"${NAME:-Don't know}"`. In every other `${...}` a `'` starts a quoted string.
 */
internal class ShellParamExpansion(
    private val inQuotes: Boolean,
    /** Where the default word starts in the input, or `null` without one. */
    private val defaultWordStart: Int?,
) {
    /** Whether a `'` at [index] is a plain character. In the key of an array, before the word, it is a quote. */
    fun isSingleQuoteLiteral(index: Int): Boolean = inQuotes && defaultWordStart != null && index >= defaultWordStart
}

/**
 * Where the default word starts, when [input], placed right after `${`, holds a parameter followed by
 * `-`, `=`, `?` or `+`, with or without a `:` before it. `null` for every other expansion.
 */
internal fun defaultWordStartAhead(input: CharStream): Int? {
    var offset = if (input.LA(1) == '!'.code) 2 else 1
    val nameStart = offset
    while (isNameChar(input.LA(offset))) offset++
    if (offset == nameStart) {
        // `$@` and `$*` are the special parameters that people give a default.
        if (input.LA(offset) != '@'.code && input.LA(offset) != '*'.code) return null
        offset++
    }
    if (input.LA(offset) == '['.code) {
        // The open quote in the key. Brackets in quotes or after a backslash belong to the key's text.
        var quote: Int? = null
        var depth = 0
        do {
            when (val ch = input.LA(offset)) {
                IntStream.EOF, '\n'.code -> return null
                '\\'.code -> if (quote != '\''.code) offset++
                '\''.code, '"'.code -> if (quote == null) quote = ch else if (quote == ch) quote = null
                '['.code -> if (quote == null) depth++
                ']'.code -> if (quote == null) depth--
            }
            offset++
        } while (depth > 0)
    }
    if (input.LA(offset) == ':'.code) offset++
    return when (input.LA(offset)) {
        '-'.code, '='.code, '?'.code, '+'.code -> input.index() + offset
        else -> null
    }
}

private fun isNameChar(ch: Int): Boolean =
    ch in 'a'.code..'z'.code || ch in 'A'.code..'Z'.code || ch in '0'.code..'9'.code || ch == '_'.code
