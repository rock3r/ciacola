package dev.sebastiano.ciacola.inspector.design

import dev.sebastiano.ciacola.core.fonts.google.GoogleFontDeckEdit
import dev.sebastiano.ciacola.core.fonts.pairing.FontRole
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver

/**
 * The font picker that opened a font sheet, so the sheet can use the family the author adds there.
 *
 * @property pairRole The pairing role the picker edits, such as Display for the `title` role; the
 *   Pair Fonts sheet locks it first.
 * @property applyLabel The undo label of Add when [apply] is set, such as `Add font “Bitter” to Title`.
 * @property apply Sets the picker's value to a family in a document, in the same undo step as the
 *   family's declaration. `null` when Add only adds the family to the deck.
 */
class FontSheetTarget(
    val pairRole: FontRole?,
    val applyLabel: ((family: String) -> String)? = null,
    val apply: ((document: DeckDocument, family: String) -> DeckDocument)? = null,
)

/**
 * Opens the Pair Fonts and Browse Google Fonts sheets. Studio sets one on the Theme and Design
 * inspector controllers; without one, their font pickers show neither entry.
 */
interface FontSheetLauncher {
    fun pairFonts(target: FontSheetTarget)

    fun browseGoogleFonts(target: FontSheetTarget)
}

/** The pairing role that the theme typography [role] belongs to, or `null` for a role outside the three. */
fun pairRoleOfTypography(role: String): FontRole? =
    GoogleFontDeckEdit.ROLE_STYLES.entries.firstOrNull { role in it.value }?.key

/** The target of the Deck Theme Type tab's Font picker: the typography [role] of the theme being edited. */
fun DocumentThemeInspectorController.fontSheetTarget(role: String): FontSheetTarget {
    val themeName = activeThemeName
    return FontSheetTarget(
        pairRole = pairRoleOfTypography(role),
        applyLabel = { family -> "Add font “$family” to ${humanizeTokenKey(role)}" },
        apply = { doc, family ->
            val theme = doc.themes[themeName] ?: DocumentThemeResolver.resolveThemeSpec(doc, themeName)
            val typography = LinkedHashMap(theme.typography)
            typography[role] = (theme.typography[role] ?: TextStyleOverride()).copy(font = family)
            doc.copy(
                themes = LinkedHashMap(doc.themes).apply { put(themeName, theme.copy(typography = typography)) },
                defaultTheme = doc.defaultTheme ?: themeName,
            )
        },
    )
}
