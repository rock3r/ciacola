package dev.sebastiano.ciacola.document

/**
 * Groups `by: character` delivery tokens so that a programming ligature (such as `->` or `===`)
 * is delivered as one unit when its font draws it as one glyph (#306).
 *
 * Tokens and their addresses stay one per character. Only the delivery timing changes: every
 * character of a ligature shares the same unit, so the planner starts them together and the
 * ligature does not split apart mid-build. This is a narrow fix. It does not query the shaper;
 * it matches a fixed list of sequences, and only in runs whose font is known to ligate them.
 */
object ProgrammingLigatures {

    /** Sequences merged into one unit, longest first so `===` wins over `==`. */
    val SEQUENCES: List<String> = listOf(
        "===", "!==", "...",
        "->", "<-", "=>", "--", "//", "/*", "*/", "==", "!=", "<=", ">=",
        "::", "..", "&&", "||", "++", "?:", "!!", "?.", "|>",
    ).sortedByDescending { it.length }

    /**
     * Font families (compared without case, spaces, or hyphens) that draw [SEQUENCES] as
     * ligatures. The `NL` ("no ligatures") variants are deliberately absent.
     */
    private val LIGATING_FAMILIES: Set<String> = setOf("jetbrainsmono", "firacode", "cascadiacode")

    /** Typography roles that default to the theme's monospace family (JetBrains Mono). */
    private val MONO_ROLES: Set<String> = setOf("code", "codeemphasis", "codecompact")

    /** Returns `true` if [familyName] is a font family known to ligate [SEQUENCES]. */
    fun isLigatingFamily(familyName: String?): Boolean {
        if (familyName.isNullOrBlank()) return false
        val key = familyName.lowercase().filterNot { it == ' ' || it == '-' || it == '_' }
        return key in LIGATING_FAMILIES
    }

    /**
     * Returns the UTF-16 ranges of [payload]'s plain text whose resolved font ligates. A run's
     * font is its own `font`, else the payload's `font`, else the theme typography override for
     * the payload's `style`, else the role default (the monospace family for code roles).
     */
    fun ligatingRanges(payload: TextPayload, themeTypography: Map<String, TextStyleOverride>): List<IntRange> {
        val nodeFont = payload.font
            ?: payload.style?.let { themeTypography[it]?.font }
        val nodeLigates = if (nodeFont != null) {
            isLigatingFamily(nodeFont)
        } else {
            payload.style?.lowercase() in MONO_ROLES
        }
        return when (val value = payload.value) {
            is RichTextValue.Plain -> if (nodeLigates && value.text.isNotEmpty()) listOf(value.text.indices) else emptyList()
            is RichTextValue.Runs -> buildList {
                var offset = 0
                for (run in value.runs) {
                    val ligates = if (run.font != null) isLigatingFamily(run.font) else nodeLigates
                    if (ligates && run.text.isNotEmpty()) add(offset until offset + run.text.length)
                    offset += run.text.length
                }
            }
        }
    }

    /**
     * Assigns a delivery unit index to each of [tokens] (character tokens of [text], in text
     * order). Adjacent tokens that together spell one of [SEQUENCES] inside a single range of
     * [ligatingRanges] share a unit; every other token is a unit of its own. Matching is greedy
     * from the left, longest sequence first.
     */
    fun characterUnits(text: String, tokens: List<TextToken>, ligatingRanges: List<IntRange>): IntArray {
        val units = IntArray(tokens.size)
        var unit = 0
        var i = 0
        while (i < tokens.size) {
            val span = if (ligatingRanges.isEmpty()) 1 else matchLength(text, tokens, i, ligatingRanges)
            for (k in i until i + span) units[k] = unit
            unit++
            i += span
        }
        return units
    }

    /** Number of tokens starting at [index] that form a ligature, or 1 when none matches. */
    private fun matchLength(text: String, tokens: List<TextToken>, index: Int, ligatingRanges: List<IntRange>): Int {
        val start = tokens[index].start
        val range = ligatingRanges.firstOrNull { start in it } ?: return 1
        for (seq in SEQUENCES) {
            // Each sequence is ASCII, so one character is one token of one UTF-16 unit.
            val n = seq.length
            if (index + n > tokens.size) continue
            val end = start + n
            if (end - 1 > range.last || !text.startsWith(seq, start)) continue
            // The characters must be adjacent tokens with nothing (such as a space) between them.
            var contiguous = true
            for (k in 0 until n) {
                val tok = tokens[index + k]
                if (tok.start != start + k || tok.endExclusive != start + k + 1) {
                    contiguous = false
                    break
                }
            }
            if (contiguous) return n
        }
        return 1
    }
}
