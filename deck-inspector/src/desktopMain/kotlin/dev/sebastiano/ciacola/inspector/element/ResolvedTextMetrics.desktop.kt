package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.isSpecified
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.core.fonts.DefaultDeckFonts
import dev.sebastiano.ciacola.core.fonts.DrawnFontWeights
import dev.sebastiano.ciacola.core.fonts.FontAxisCatalog
import dev.sebastiano.ciacola.document.DeckFontAxes
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRoleBase
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.inspector.document.SP_TO_DOCUMENT_UNITS
import dev.sebastiano.ciacola.theme.DeckTheme

/**
 * The style a text node renders with, in document units, resolved the way the renderer does: the
 * preset's role style, then the deck theme's override for that role, then the node's own values.
 * [lineHeight] is `null` when the font's natural line height applies (a size set without a line
 * height). [align] and [color] are `null` when neither the node nor the deck theme sets them.
 */
internal data class ResolvedTextMetrics(
    val size: Double,
    val lineHeight: Double?,
    val weight: Int,
    val font: String?,
    val tracking: Double,
    val italic: Boolean,
    val align: String?,
    val color: String?,
)

internal fun resolveTextMetrics(
    payload: TextPayload,
    theme: DeckTheme,
    themeOverrides: Map<String, TextStyleOverride>,
): ResolvedTextMetrics {
    val base = theme.typography.roleStyle(payload.style)
    val override = payload.style?.let { themeOverrides[it] }
    val roleSize = override?.size ?: base.fontSize.toDocumentUnits() ?: DEFAULT_TEXT_SIZE
    val roleLineHeight = lineHeightFor(
        explicit = override?.lineHeight,
        explicitSize = override?.size,
        size = roleSize,
        inherited = base.lineHeight.toDocumentUnits(),
    )
    val size = payload.size ?: roleSize
    return ResolvedTextMetrics(
        size = size,
        lineHeight = lineHeightFor(payload.lineHeight, payload.size, size, roleLineHeight),
        weight = payload.weight ?: override?.weight ?: base.fontWeight?.weight ?: DEFAULT_TEXT_WEIGHT,
        font = payload.font ?: override?.font,
        tracking = payload.tracking ?: override?.tracking ?: base.letterSpacing.toDocumentUnits() ?: 0.0,
        italic = payload.italic ?: override?.italic ?: (base.fontStyle == FontStyle.Italic),
        align = payload.align ?: override?.align,
        color = payload.color ?: override?.color,
    )
}

/**
 * What a text node inherits from its role (the preset's style, then the deck theme's override).
 *
 * A role without a font in the theme draws with Inter or JetBrains Mono. [TextRoleBase.styleFont] is then that
 * font, spelled as in [declaredFonts] when the deck has it. The edit that writes the name declares the font if
 * the deck does not. In a deck without any fonts it is `null`, because a font name has no effect there.
 */
internal fun resolveTextRoleBase(
    payload: TextPayload,
    theme: DeckTheme,
    themeOverrides: Map<String, TextStyleOverride>,
    fonts: DrawnFontWeights,
    declaredFonts: List<DeckFontDeclaration>,
    axisCatalog: FontAxisCatalog,
): TextRoleBase {
    val base = theme.typography.roleStyle(payload.style)
    val override = payload.style?.let { themeOverrides[it] }
    val defaultFont = if (base.fontFamily == theme.typography.monoFontFamily) DefaultDeckFonts.MONO_NAME else DefaultDeckFonts.SANS_NAME
    return TextRoleBase(
        weight = override?.weight ?: base.fontWeight?.weight ?: DEFAULT_TEXT_WEIGHT,
        italic = override?.italic ?: (base.fontStyle == FontStyle.Italic),
        axisWeight = override?.axes?.get("wght"),
        font = override?.font,
        fonts = fonts,
        styleFont = override?.font
            ?: DeckFontFamilyChoices.declaredName(defaultFont, DeckFontFamilyChoices.declaredFamilies(declaredFonts))
            ?: defaultFont.takeIf { declaredFonts.isNotEmpty() },
        styleSize = override?.size ?: base.fontSize.toDocumentUnits() ?: DEFAULT_TEXT_SIZE,
        styleColor = override?.color ?: DEFAULT_TEXT_COLOR,
        fontAxes = DeckFontAxes(declaredFonts, axisCatalog),
    )
}

/** Mirrors the renderer: values under 6 are `em` multipliers, and a new size without a line height drops the inherited one. */
private fun lineHeightFor(explicit: Double?, explicitSize: Double?, size: Double, inherited: Double?): Double? = when {
    explicit != null -> if (explicit < 6.0) explicit * size else explicit
    explicitSize != null -> null
    else -> inherited
}

private fun TextUnit.toDocumentUnits(): Double? = if (isSpecified) value * SP_TO_DOCUMENT_UNITS else null

private const val DEFAULT_TEXT_SIZE = 60.0
private const val DEFAULT_TEXT_WEIGHT = 400

/** The colour token that the renderer draws text with when neither the text nor its role sets a colour. */
internal const val DEFAULT_TEXT_COLOR = "ink"
