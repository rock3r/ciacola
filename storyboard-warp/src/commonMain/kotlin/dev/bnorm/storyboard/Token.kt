package dev.bnorm.storyboard

/**
 * The [Token] that will be passed to the diffing algorithm to find structural similarities.
 *
 * We are using a combination of the [content], and the `primary` [scope] + its [depth] to find
 * `anchor`s.
 */
class Token(
    /** The actual content of the parsed token. */
    val content: String,
    /** The primary scope */
    val scope: String,
    /** The depth of the primary scope. */
    val depth: Int,
    /* More context for animations and rendering. */
    val language: Language,
    val allScopes: List<String>,
    val lineNumber: Int,
    val startIndex: Int,
    val endIndex: Int
) {
    /** The underlying unique key that was assigned to the token.
     * This is guaranteed to be stable across a story board. */
    private var key: String? = null

    fun hasKey(): Boolean {
        return key != null
    }

    fun assignKey(newKey: String) {
        val key = key
        check(key == null) { "Cannot override `key` for $this" }
        this.key = newKey
    }

    fun key(): String {
        val contentId = key
        check(contentId != null) { "`key` was not assigned to $this" }
        return contentId
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Token) return false
        if (depth != other.depth) return false
        if (content != other.content) return false
        if (scope != other.scope) return false

        return true
    }

    override fun hashCode(): Int {
        var result = depth
        result = 31 * result + content.hashCode()
        result = 31 * result + scope.hashCode()
        return result
    }

    override fun toString(): String {
        return "Token(content='$content', scope='$scope', depth=$depth, lineNumber=$lineNumber, startIndex=$startIndex, endIndex=$endIndex)"
    }
}

private val CODE_MULTI_CHAR_OPERATORS = arrayOf(
    "===", "!==", "&&", "||", "==", "!=", ">=", "<=", "!!", "?:", "::", "->", "..",
)

/**
 * Splits multi-token spans (such as `"(s"`, `"(s)"`, `"  s"`, or `"(s, alpha "`) into
 * atomic lexical code tokens while preserving each slice's exact syntax highlight scope and line
 * offsets, so delimiters like `'('` and `')'` and identifiers like `'s'` match individually across
 * single-line <-> multi-line code reflows.
 */
internal fun List<Token>.splitIntoLexicalTokens(): List<Token> = buildList(size * 2) {
    for (token in this@splitIntoLexicalTokens) {
        val text = token.content
        if (text.length <= 1) {
            add(token)
            continue
        }
        var offset = 0
        while (offset < text.length) {
            val multiOp = CODE_MULTI_CHAR_OPERATORS.firstOrNull { op -> text.startsWith(op, offset) }
            val end = when {
                multiOp != null -> offset + multiOp.length
                text[offset].isWordPart() -> {
                    var i = offset + 1
                    while (i < text.length && (text[i].isWordPart() || text[i].isJoiner())) i++
                    i
                }
                text[offset].isWhitespace() -> {
                    var i = offset + 1
                    while (i < text.length && text[i].isWhitespace()) i++
                    i
                }
                else -> text.symbolEnd(offset)
            }
            if (offset == 0 && end == text.length) {
                add(token)
            } else {
                add(
                    Token(
                        content = text.substring(offset, end),
                        scope = token.scope,
                        depth = token.depth,
                        language = token.language,
                        allScopes = token.allScopes,
                        lineNumber = token.lineNumber,
                        startIndex = token.startIndex + offset,
                        endIndex = token.startIndex + end,
                    )
                )
            }
            offset = end
        }
    }
}

private const val ZERO_WIDTH_NON_JOINER = '\u200C'
private const val ZERO_WIDTH_JOINER = '\u200D'

private fun Char.isJoiner(): Boolean = this == ZERO_WIDTH_JOINER || this == ZERO_WIDTH_NON_JOINER

/** Accents, vowel signs, emoji variation selectors and keycap frames: they draw on the character before them. */
private fun Char.isCombining(): Boolean = when (category) {
    CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK, CharCategory.ENCLOSING_MARK -> true
    else -> false
}

private fun Char.isWordPart(): Boolean = isLetterOrDigit() || this == '_' || isCombining()

/** The end of the code point at [index]: two chars for a surrogate pair. */
private fun String.codePointEnd(index: Int): Int =
    if (this[index].isHighSurrogate() && index + 1 < length && this[index + 1].isLowSurrogate()) index + 2 else index + 1

/** One half of a flag emoji, such as the `🇮` of `🇮🇹`. */
private fun String.isRegionalIndicatorAt(index: Int): Boolean =
    index + 1 < length && this[index] == '\uD83C' && this[index + 1] in '\uDDE6'..'\uDDFF'

/** An emoji skin tone, or a tag character that names the region of a flag such as Scotland's. */
private fun String.isEmojiModifierAt(index: Int): Boolean = index + 1 < length && (
    (this[index] == '\uD83C' && this[index + 1] in '\uDFFB'..'\uDFFF') ||
        (this[index] == '\uDB40' && this[index + 1] in '\uDC20'..'\uDC7F')
    )

/**
 * The end of the symbol at [start], with everything that draws as one glyph with it. Each token draws as
 * its own text, so a flag or an emoji split into two tokens would draw as two wrong glyphs.
 */
private fun String.symbolEnd(start: Int): Int {
    var end = codePointEnd(start)
    if (isRegionalIndicatorAt(start) && isRegionalIndicatorAt(end)) end += 2
    while (end < length) {
        end = when {
            this[end].isCombining() -> end + 1
            isEmojiModifierAt(end) -> end + 2
            this[end] == ZERO_WIDTH_JOINER && end + 1 < length -> codePointEnd(end + 1)
            else -> return end
        }
    }
    return end
}
