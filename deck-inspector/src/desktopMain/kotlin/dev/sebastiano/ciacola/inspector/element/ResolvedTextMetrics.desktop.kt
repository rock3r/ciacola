package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.isSpecified
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRoleBase
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.theme.DeckTheme

/**
 * The size, line height, weight and font a text node renders with, in document units, resolved the
 * way the renderer does: the preset's role style, then the deck theme's override for that role, then
 * the node's own values. [lineHeight] is `null` when the font's natural line height applies (a size
 * set without a line height).
 */
internal data class ResolvedTextMetrics(
    val size: Double,
    val lineHeight: Double?,
    val weight: Int,
    val font: String?,
)

/** Preset `sp` to document units: the stage renders the 1920x1080 document at this density. */
internal val SP_TO_DOCUMENT_UNITS = DocumentRenderConfig().baseDensity.toDouble()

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
    )
}

/** The weight and slant a text node inherits from its role (the preset's style, then the deck theme's override). */
internal fun resolveTextRoleBase(payload: TextPayload, theme: DeckTheme, themeOverrides: Map<String, TextStyleOverride>): TextRoleBase {
    val base = theme.typography.roleStyle(payload.style)
    val override = payload.style?.let { themeOverrides[it] }
    return TextRoleBase(
        weight = override?.weight ?: base.fontWeight?.weight ?: DEFAULT_TEXT_WEIGHT,
        italic = override?.italic ?: (base.fontStyle == FontStyle.Italic),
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
