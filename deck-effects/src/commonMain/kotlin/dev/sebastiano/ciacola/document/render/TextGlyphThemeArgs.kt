package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.graphics.Color
import dev.sebastiano.ciacola.document.TextGlyphPresetDeclarations
import dev.sebastiano.ciacola.effects.v2.EffectArgs

/**
 * Theme colours for the glyph painting presets: `outlineDraw` without a `strokeColor` strokes in
 * the slide's accent, and `auroraFill` resolves each entry of its `colors` list (hex or theme
 * token, default accent and secondary) to a colour.
 */
internal fun EffectArgs.withThemeGlyphColors(effectId: String, colorResolver: DocumentColorResolver): EffectArgs = when (effectId) {
    TextGlyphPresetDeclarations.OUTLINE_DRAW -> {
        if (values["strokeColor"] is Color) {
            this
        } else {
            colorResolver.resolveOrNull("accent")?.let { EffectArgs(values + ("strokeColor" to it)) } ?: this
        }
    }
    TextGlyphPresetDeclarations.AURORA_FILL -> {
        val raw = values["colors"] as? String ?: TextGlyphPresetDeclarations.AURORA_DEFAULT_COLORS
        val colors = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.mapNotNull { colorResolver.resolveOrNull(it) }
        if (colors.size >= 2) EffectArgs(values + ("colors" to colors.take(3))) else this
    }
    else -> this
}
