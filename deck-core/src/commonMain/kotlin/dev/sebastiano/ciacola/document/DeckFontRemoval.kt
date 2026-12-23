package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices

/**
 * Removing a font family from a deck's `fonts`. The deck keeps a family while something still
 * uses it, so a removal never leaves a theme role, text, glyph particles, build step, font cycle,
 * system font fallback or emoji fallback without the family it needs.
 */
object DeckFontRemoval {
    /** [document] without any face of [family]. */
    fun withoutFamily(document: DeckDocument, family: String): DeckDocument =
        document.copy(fonts = document.fonts.filterNot { it.family == family })

    /**
     * Whether removing [family] would leave something without its font: a field names it, or the
     * renderer falls back to it ([DeckFontReferences] lists both), or the deck's font checks
     * report more broken fallbacks without it than with it.
     */
    fun isInUse(document: DeckDocument, family: String): Boolean {
        if (document.fonts.none { it.family == family }) return false
        if (DeckFontReferences.of(document).any { drawsWith(document, it, family) }) return true
        return fontIssueCount(withoutFamily(document, family)) > fontIssueCount(document)
    }

    /**
     * Whether [reference] draws with the declared [family]. The font resolver takes the exact name
     * first, then ignores case, spaces and punctuation, so `JetBrainsMono` draws with a declared
     * `JetBrains Mono`.
     */
    fun drawsWith(document: DeckDocument, reference: DeckFontReference, family: String): Boolean =
        reference.family == family ||
            (DeckFontFamilyChoices.sameFamily(reference.family, family) && document.fonts.none { it.family == reference.family })

    /**
     * The font declaration issues of [document]. A placeholder face keeps the checks on when the
     * family being removed is the deck's only one: validation skips them for a deck with no fonts.
     */
    private fun fontIssueCount(document: DeckDocument): Int {
        val withPlaceholder = document.copy(fonts = document.fonts + PLACEHOLDER)
        return DeckDocumentCodec.validate(withPlaceholder).count { it.code.startsWith("FONT_") }
    }

    private val PLACEHOLDER = DeckFontDeclaration(family = "\u0000ciacola-placeholder", src = "fonts/placeholder.ttf")
}
