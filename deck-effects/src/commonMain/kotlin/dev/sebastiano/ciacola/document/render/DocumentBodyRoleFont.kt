package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.text.TextStyle
import dev.sebastiano.ciacola.core.fonts.FontAxes
import dev.sebastiano.ciacola.document.forStyle

/** The theme typography role that tables and charts take their font from. */
private const val BODY_ROLE = "body"

/**
 * [style] in the font family and variable font axes of the theme's `body` role: the font of a
 * table's cells and a chart's labels, which have no font field of their own. Without a `body` font
 * in the theme, or when the deck does not declare it, [style] is returned as it is.
 *
 * Only the family and the axes come from the role. The size, weight and colour stay those of
 * [style]. A [style] that sets a weight is drawn at that weight, so it does not take the role's
 * `wght` (see [FontAxes.merge]): a table header stays bolder than the rows for any `wght`.
 *
 * It looks the font up, so call it when a look is built and remembered, not on every frame.
 */
internal fun DocumentColorResolver.inBodyRoleFont(style: TextStyle): TextStyle {
    val role = themeSpec?.typography?.forStyle(BODY_ROLE) ?: return style
    val family = role.font?.takeIf { it.isNotBlank() } ?: return style
    val axes = FontAxes.merge(inherited = role.axes, own = emptyMap(), ownWeight = style.fontWeight?.weight)
    return resolveDocumentFontStyle(fontResolverHandle, family, style, axes)
}
