package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb

/**
 * An ordered list of colours stored in one effect argument as a comma-separated string, such as
 * `auroraFill`'s `colors` (`"accent, secondary, #7CE0C3"`). Each entry is a theme colour token or a
 * hex colour.
 *
 * The string stays the on-disk format, so decks written before the list editor load and render
 * unchanged. Studio's colour list editor reads the string with [parse] and writes it back with
 * [serialize]; the renderer and the lint read the same string.
 */
object ColorListArg {
    private val TOKEN: Regex = Regex("^[A-Za-z][A-Za-z0-9._-]*$")

    /** One list entry: a theme colour [Token] or a [Custom] hex colour. [Invalid] keeps text that is neither. */
    @Immutable
    sealed interface Entry {
        /** The text this entry writes into the list. */
        val text: String

        @Immutable
        data class Token(val token: String) : Entry {
            override val text: String get() = token
        }

        @Immutable
        data class Custom(val color: Color) : Entry {
            override val text: String get() = toHex(color)
        }

        @Immutable
        data class Invalid(override val text: String) : Entry
    }

    /** The trimmed entries of [raw], or an empty list for a blank or missing value. */
    fun parse(raw: String?): List<Entry> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(',').map { parseEntry(it) }
    }

    /** One entry from its text: a hex colour, a theme token, or [Entry.Invalid]. */
    fun parseEntry(text: String): Entry {
        val trimmed = text.trim()
        ParamResolver.parseHexColorOrNull(trimmed)?.let { return Entry.Custom(it) }
        if (TOKEN.matches(trimmed)) return Entry.Token(trimmed)
        return Entry.Invalid(trimmed)
    }

    /** The comma-separated text for [entries], as the renderer and the lint read it. */
    fun serialize(entries: List<Entry>): String = entries.joinToString(", ") { it.text }

    /** `#RRGGBB` for an opaque colour, `#AARRGGBB` otherwise, in upper case. */
    fun toHex(color: Color): String {
        val argb = color.toArgb()
        val alpha = (argb ushr 24) and 0xFF
        return if (alpha == 0xFF) {
            "#" + (argb and 0xFFFFFF).toString(16).uppercase().padStart(6, '0')
        } else {
            "#" + (argb.toLong() and 0xFFFFFFFFL).toString(16).uppercase().padStart(8, '0')
        }
    }

    /**
     * [entries] with one more colour at the end: the first of [preferredTokens] not used yet, or
     * the first preferred token when all are in use. Returns [entries] unchanged at [maxSize].
     */
    fun add(entries: List<Entry>, maxSize: Int, preferredTokens: List<String>): List<Entry> {
        if (entries.size >= maxSize) return entries
        val used = entries.mapNotNullTo(mutableSetOf()) { (it as? Entry.Token)?.token }
        val next = preferredTokens.firstOrNull { it !in used } ?: preferredTokens.firstOrNull() ?: return entries
        return entries + Entry.Token(next)
    }

    /** [entries] without the one at [index]; unchanged at [minSize] or for an index out of range. */
    fun remove(entries: List<Entry>, index: Int, minSize: Int): List<Entry> {
        if (entries.size <= minSize || index !in entries.indices) return entries
        return entries.filterIndexed { i, _ -> i != index }
    }

    /** [entries] with the one at [index] moved by [delta] places; unchanged when it would leave the list. */
    fun move(entries: List<Entry>, index: Int, delta: Int): List<Entry> {
        val target = index + delta
        if (index !in entries.indices || target !in entries.indices || delta == 0) return entries
        val out = entries.toMutableList()
        val moved = out.removeAt(index)
        out.add(target, moved)
        return out
    }

    /** [entries] with the one at [index] replaced by [entry]. */
    fun replace(entries: List<Entry>, index: Int, entry: Entry): List<Entry> {
        if (index !in entries.indices) return entries
        return entries.toMutableList().also { it[index] = entry }
    }
}
