package dev.sebastiano.ciacola.inspector.lint

private const val TEXT_STYLE = 0xFE0E
private const val EMOJI_STYLE = 0xFE0F
private const val JOINER = 0x200D
private const val KEYCAP = 0x20E3
private val SKIN_TONES = 0x1F3FB..0x1F3FF
private val FLAG_LETTERS = 0x1F1E6..0x1F1FF

/** The hidden characters that spell the region in flags such as the one of Scotland. */
private val FLAG_TAGS = 0xE0020..0xE007F

/** Bullets that never count, also when a font draws them in color. */
private val DECORATIVE_BULLETS = setOf(0x2726, 0x2022, 0x25CF, 0x25CB, 0x25AA, 0x25B8, 0x25BA)

/**
 * This text without the emoji that it starts with, or `null` when it starts with something else.
 *
 * Many symbols, such as a check mark or an arrow, have an emoji form but show as plain text. They count only
 * when U+FE0F follows and asks for that form. Emoji of several characters go as a whole: flags, keycaps, emoji
 * with a skin tone and joined ones such as a family.
 */
internal fun String.withoutLeadingEmoji(): String? {
    if (isEmpty() || codePointAt(0) in DECORATIVE_BULLETS) return null
    var end = 0
    while (true) {
        val next = emojiEnd(end)
        if (next == end) break
        end = next
    }
    return if (end == 0) null else substring(end)
}

/** Where the emoji at [start] ends, or [start] when there is none. */
private fun String.emojiEnd(start: Int): Int {
    val first = codePointOrNull(start) ?: return start
    var end = start + Character.charCount(first)
    val second = codePointOrNull(end)
    // Digits, # and * are emoji for Unicode, but only as a part of a keycap.
    if (first < 0x80) {
        val isKeycap = second == EMOJI_STYLE && codePointOrNull(end + 1) == KEYCAP
        return if (isKeycap) end + 2 else start
    }
    if (first in FLAG_LETTERS) {
        return if (second != null && second in FLAG_LETTERS) end + Character.charCount(second) else start
    }
    val showsAsEmoji = when (second) {
        TEXT_STYLE -> false
        EMOJI_STYLE -> Character.isEmoji(first)
        in SKIN_TONES -> Character.isEmojiModifierBase(first)
        else -> Character.isEmojiPresentation(first)
    }
    if (!showsAsEmoji) return start

    end = skipModifiers(end)
    while (codePointOrNull(end) == JOINER) {
        val joined = codePointOrNull(end + 1)?.takeIf(Character::isEmoji) ?: break
        end = skipModifiers(end + 1 + Character.charCount(joined))
    }
    return end
}

/** The first place from [start] on without a style, a skin tone or a flag tag. */
private fun String.skipModifiers(start: Int): Int {
    var end = start
    while (true) {
        val next = codePointOrNull(end) ?: return end
        if (next != EMOJI_STYLE && next !in SKIN_TONES && next !in FLAG_TAGS) return end
        end += Character.charCount(next)
    }
}

private fun String.codePointOrNull(index: Int): Int? = if (index < length) codePointAt(index) else null
