package dev.sebastiano.ciacola.document

import androidx.compose.ui.graphics.Color
import dev.sebastiano.ciacola.theme.DeckCodePalette
import dev.sebastiano.ciacola.theme.DeckColors
import dev.sebastiano.ciacola.theme.DeckThemes

/**
 * The theme colour tokens an author can pick for a colour argument, and their swatches.
 *
 * The swatches follow the renderer's order for a token: the slide palette, then the document
 * theme's `colors`, then the theme preset with its code scheme. They are for display in Studio
 * only; the renderer resolves tokens itself.
 */
object ThemeColorTokens {
    /** Tokens offered in pickers, in the order the Theme inspector lists them. */
    val PICKABLE: List<String> = listOf(
        "accent",
        "secondary",
        "positive",
        "warning",
        "danger",
        "foreground",
        "muted",
        "subtle",
        "background",
        "surface",
        "elevatedSurface",
        "border",
        "onAccent",
    )

    /**
     * The colour [token] shows on [slideId] with theme [themeName] of [document], or `null` when
     * the token is unknown.
     */
    fun swatch(document: DeckDocument, themeName: String?, slideId: String?, token: String): Color? {
        val themeKey = themeName?.takeIf { it in document.themes } ?: document.defaultTheme?.takeIf { it in document.themes }
            ?: document.themes.keys.firstOrNull()
        val theme = themeKey?.let { document.themes[it] }
        val palette = slideId
            ?.let { id -> document.slides.firstOrNull { it.id == id }?.palette }
            ?.let { document.palettes[it] }
        val isLight = isLightThemePreset(theme?.preset ?: themeKey)
        val preset = if (isLight) DeckThemes.KeynoteLightColors else DeckThemes.StageDarkColors
        // Like resolveDeckTheme: a theme's code scheme replaces the preset's code colours.
        val base = theme?.let { preset.copy(code = DeckCodePalette.fromScheme(resolveDeckCodeScheme(it, isLight))) } ?: preset
        return resolve(token.trim(), theme?.colors.orEmpty(), palette, base, depth = 0)
    }

    private fun resolve(
        key: String,
        themeColors: Map<String, String>,
        palette: SlidePaletteSpec?,
        base: DeckColors,
        depth: Int,
    ): Color? {
        if (depth > 3) return null
        // The renderer's literal syntax (`#F80`, `rgb(...)`, ...), so theme and palette values read the same.
        ColorLiterals.parse(key)?.let { return it }
        val fromPalette = when (key) {
            "canvas", "background" -> palette?.canvas
            "ink", "foreground" -> palette?.ink
            "mutedInk", "muted" -> palette?.mutedInk
            "accent" -> palette?.accent
            "surface" -> palette?.surface
            "border" -> palette?.border
            else -> null
        }
        // Like the renderer's resolveToken: a palette entry decides the colour, and every alias
        // keeps the slide palette while it is followed.
        if (fromPalette != null) return resolve(fromPalette.trim(), themeColors, palette, base, depth + 1)
        val aliases = when (key) {
            "codeBackground", "code.background" -> listOf("codeBackground", "code.background")
            "codeForeground", "code.foreground" -> listOf("codeForeground", "code.foreground")
            "code.functionCall", "code.function" -> listOf("code.functionCall", "code.function")
            "background", "canvas" -> listOf("background", "canvas")
            "foreground", "ink" -> listOf("foreground", "ink")
            "muted", "mutedInk" -> listOf("muted", "mutedInk")
            else -> listOf(key)
        }
        for (alias in aliases) {
            val raw = themeColors[alias] ?: continue
            resolve(raw.trim(), themeColors, palette, base, depth + 1)?.let { return it }
        }
        return when (key) {
            "canvas", "background" -> base.background
            "ink", "foreground" -> base.foreground
            "mutedInk", "muted" -> base.muted
            "subtle" -> base.subtle
            "accent" -> base.accent
            "secondary" -> base.secondary
            "positive" -> base.positive
            "warning" -> base.warning
            "danger" -> base.danger
            "surface" -> base.surface
            "elevatedSurface" -> base.elevatedSurface
            "border" -> base.border
            "onAccent" -> base.onAccent
            "codeBackground", "code.background" -> base.code.background
            "codeForeground", "code.foreground" -> base.code.foreground
            "code.keyword" -> base.code.keyword
            "code.string" -> base.code.string
            "code.comment" -> base.code.comment
            "code.number" -> base.code.number
            "code.type" -> base.code.type
            "code.functionDeclaration" -> base.code.functionDeclaration
            "code.functionCall", "code.function" -> base.code.functionCall
            "code.property" -> base.code.property
            "code.annotation" -> base.code.annotation
            "code.punctuation" -> base.code.punctuation
            "code.invalid" -> base.code.invalid
            "code.constant" -> base.code.constant
            "code.attribute" -> base.code.attribute
            "code.tag" -> base.code.tag
            "code.operator" -> base.code.operator
            "code.preprocessor" -> base.code.preprocessor
            "transparent" -> Color.Transparent
            "black" -> Color.Black
            "white" -> Color.White
            else -> null
        }
    }
}
