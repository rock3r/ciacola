package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration

/**
 * Removing a font family from a deck's `fonts`. The deck keeps a family while something still
 * names it, so a removal never leaves a theme role, text or system font fallback pointing at a
 * family the deck no longer declares.
 */
object DeckFontRemoval {
    /** [document] without any face of [family]. */
    fun withoutFamily(document: DeckDocument, family: String): DeckDocument =
        document.copy(fonts = document.fonts.filterNot { it.family == family })

    /**
     * Whether removing [family] would leave a reference to it: the deck's validation reports more
     * unknown fonts or broken fallbacks without it than with it.
     */
    fun isInUse(document: DeckDocument, family: String): Boolean {
        if (document.fonts.none { it.family == family }) return false
        return fontIssueCount(withoutFamily(document, family)) > fontIssueCount(document)
    }

    /**
     * The font issues of [document]. A placeholder face keeps the font checks on when the family
     * being removed is the deck's only one: validation skips them for a deck with no fonts.
     */
    private fun fontIssueCount(document: DeckDocument): Int {
        val withPlaceholder = document.copy(fonts = document.fonts + PLACEHOLDER)
        return DeckDocumentCodec.validate(withPlaceholder).count { it.code == "UNKNOWN_FONT" || it.code.startsWith("FONT_") }
    }

    private val PLACEHOLDER = DeckFontDeclaration(family = "\u0000ciacola-placeholder", src = "fonts/placeholder.ttf")
}
