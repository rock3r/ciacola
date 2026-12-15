package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration

/**
 * Removing a font family from a deck's `fonts`. The deck keeps a family while something still
 * names it, so a removal never leaves a theme role, text, build step, font cycle or system font
 * fallback pointing at a family the deck no longer declares.
 */
object DeckFontRemoval {
    /** [document] without any face of [family]. */
    fun withoutFamily(document: DeckDocument, family: String): DeckDocument =
        document.copy(fonts = document.fonts.filterNot { it.family == family })

    /**
     * Whether removing [family] would leave a reference to it. Something names it
     * ([DeckFontReferences]: theme roles, text, text a build step patches in, font cycles), or the
     * deck's font checks report more broken fallbacks without it than with it.
     */
    fun isInUse(document: DeckDocument, family: String): Boolean {
        if (document.fonts.none { it.family == family }) return false
        if (DeckFontReferences.of(document).any { it.family == family }) return true
        return fontIssueCount(withoutFamily(document, family)) > fontIssueCount(document)
    }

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
