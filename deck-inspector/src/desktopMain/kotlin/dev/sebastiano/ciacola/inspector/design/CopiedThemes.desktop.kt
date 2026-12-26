package dev.sebastiano.ciacola.inspector.design

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlidePaletteSpec

/** The palettes of a deck after a copy. [renamed] gives the new name of each palette that could not keep its own. */
internal class CopiedPalettes(val palettes: Map<String, SlidePaletteSpec>, val renamed: Map<String, String>)

/**
 * [own] with the palettes of [source] after them. A palette of [own] never changes, because slides
 * use it by name. A copied palette whose name is taken gets the first free name, such as `paper-2`.
 * Nothing is added when [own] has the same palette under that name, or under the name that an
 * earlier copy gave it.
 */
internal fun addCopiedPalettes(own: Map<String, SlidePaletteSpec>, source: Map<String, SlidePaletteSpec>): CopiedPalettes {
    val palettes = LinkedHashMap(own)
    val renamed = LinkedHashMap<String, String>()
    for ((name, palette) in source) {
        if (name !in own) {
            palettes[name] = palette
            continue
        }
        val numbered = generateSequence(2) { it + 1 }.map { "$name-$it" }
        // Every number counts, also after a gap that a deleted palette left.
        if (own.any { (ownName, ownPalette) -> ownPalette == palette && isNameOrNumbered(ownName, name) }) continue
        // A name of another source palette is not free: that palette keeps it.
        val free = numbered.first { it !in palettes && it !in source }
        palettes[free] = palette
        renamed[name] = free
    }
    return CopiedPalettes(palettes, renamed)
}

/** Whether [candidate] is [name] or a name that a copy of [name] can get, such as `paper-2` for `paper`. */
private fun isNameOrNumbered(candidate: String, name: String): Boolean =
    candidate == name || (candidate.startsWith("$name-") && (candidate.removePrefix("$name-").toIntOrNull() ?: 0) >= 2)

/**
 * What a copy of themes from [source] did to a deck, for the Deck Theme dialog. [before] and [after]
 * are the deck around the copy. The names read as they do in the dialog's menus.
 */
internal fun copiedThemesStatus(
    source: DeckDocument,
    before: DeckDocument,
    after: DeckDocument,
    includePalettes: Boolean,
    renamedPalettes: Map<String, String>,
): String {
    val themes = after.themes.filter { (name, theme) -> before.themes[name] != theme }.keys
    val palettes = after.palettes.filter { (name, palette) -> before.palettes[name] != palette }.keys
    val sourcePalettes = if (includePalettes) source.palettes.size else 0
    if (themes.isEmpty() && palettes.isEmpty()) {
        val all = listOfNotNull("themes".takeIf { source.themes.isNotEmpty() }, "palettes".takeIf { sourcePalettes > 0 })
        val fonts = if (after.fonts != before.fonts) " Only their missing fonts were added." else ""
        return "This deck already has the ${all.joinToString(" and ")} of '${source.id}'.$fonts"
    }
    return buildString {
        val copied = listOfNotNull(counted(themes.size, "theme"), counted(palettes.size, "palette"))
        append("Copied ${copied.joinToString(" and ")} from '${source.id}'.")
        if (themes.size + palettes.size < source.themes.size + sourcePalettes) append(" This deck already had the rest.")
        val replaced = themes.filter { it in before.themes }
        if (replaced.isNotEmpty()) append(" Replaced themes with the same name: ${replaced.joinToString(", ", transform = ::humanizeTokenKey)}.")
        if (renamedPalettes.isNotEmpty()) {
            val names = renamedPalettes.entries.joinToString(", ") { (old, new) -> "${humanizeTokenKey(old)} is now ${humanizeTokenKey(new)}" }
            append(" Copied palettes with a new name, because the old one was taken: $names.")
        }
    }
}

/** `1 theme`, `2 themes`, or `null` for none. */
private fun counted(count: Int, noun: String): String? = when (count) {
    0 -> null
    1 -> "1 $noun"
    else -> "$count ${noun}s"
}
