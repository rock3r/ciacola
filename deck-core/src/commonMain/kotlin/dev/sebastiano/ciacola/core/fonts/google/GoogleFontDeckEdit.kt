package dev.sebastiano.ciacola.core.fonts.google

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.core.fonts.pairing.FontRole
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckFontRename
import dev.sebastiano.ciacola.document.TextStyleOverride

/**
 * The document half of embedding Google Fonts: a pure change to a [DeckDocument] that the embedder
 * commits as one `DeckDocumentStore` edit, so one undo removes it.
 *
 * The files must already be in `<deckId>.assets/fonts/<slug>/` before the edit runs.
 */
object GoogleFontDeckEdit {
    /**
     * The theme typography styles that each [FontRole] sets when a font kit is applied.
     *
     * - Display: `hero`, `title`, `heading`.
     * - Body: `subheading`, `body`, `bodyEmphasis`, `callout`, `cardTitle`, `cardBody`, `caption`.
     * - Code: `code`, `codeEmphasis`, `codeCompact`.
     */
    val ROLE_STYLES: Map<FontRole, List<String>> = mapOf(
        FontRole.Display to listOf("hero", "title", "heading"),
        FontRole.Body to listOf("subheading", "body", "bodyEmphasis", "callout", "cardTitle", "cardBody", "caption"),
        FontRole.Code to listOf("code", "codeEmphasis", "codeCompact"),
    )

    /**
     * Returns [document] with the faces in [declarations] added to `fonts`, and with each role in
     * [roles] mapped to its family in the theme [themeName].
     *
     * Each family in [declarations] replaces every declaration of the same family that the deck has
     * (as the font resolver matches names), so a family is never both system and bundled. The new
     * faces keep the `role` of the faces they replace, such as `emoji`. Other declarations keep
     * their order; the new faces go at the end. Every reference to a replaced spelling, such as a
     * system font's `fallback`, a theme role, a text font or a Font cycle, is renamed to the new
     * family, because references match declarations by exact name.
     *
     * [themeName] defaults to the deck's default theme, or to its only theme. Throws
     * [IllegalArgumentException] when [roles] is not empty and there is no such theme, or when a
     * role names a family the deck does not declare after the edit.
     */
    fun apply(
        document: DeckDocument,
        declarations: Map<String, List<DeckFontDeclaration>>,
        roles: Map<FontRole, String> = emptyMap(),
        themeName: String? = null,
    ): DeckDocument {
        val replaced = declarations.keys
        val kept = document.fonts.filter { face -> replaced.none { DeckFontFamilyChoices.sameFamily(it, face.family) } }
        // A replaced family keeps its role, so an emoji fallback family stays the emoji fallback.
        val added = declarations.flatMap { (family, faces) ->
            val role = document.fonts.firstOrNull { DeckFontFamilyChoices.sameFamily(it.family, family) && it.role != null }?.role
            if (role == null) faces else faces.map { if (it.role == null) it.copy(role = role) else it }
        }
        val fonts = kept + added
        // The replaced spellings are no longer declared, so point every reference at the new name.
        val withFonts = DeckFontRename.apply(document.copy(fonts = fonts)) { family ->
            replaced.firstOrNull { DeckFontFamilyChoices.sameFamily(it, family) } ?: family
        }
        if (roles.isEmpty()) return withFonts

        val declared = DeckFontFamilyChoices.declaredFamilies(fonts)
        for ((role, family) in roles) {
            require(DeckFontFamilyChoices.isDeclared(family, declared)) {
                "The ${role.name} font '$family' is not declared in the deck."
            }
        }
        val target = themeName ?: document.defaultTheme?.takeIf { it in document.themes } ?: document.themes.keys.singleOrNull()
        val theme = target?.let { withFonts.themes[it] }
        requireNotNull(theme) {
            if (target == null) "The deck has no default theme to apply the fonts to." else "The deck has no theme named '$target'."
        }
        val typography = theme.typography.toMutableMap()
        for ((role, family) in roles) {
            for (style in ROLE_STYLES.getValue(role)) {
                typography[style] = (typography[style] ?: TextStyleOverride()).copy(font = family)
            }
        }
        return withFonts.copy(themes = withFonts.themes + (target to theme.copy(typography = typography)))
    }
}
