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

    /** The name [raw] looks up: `@accent`, `palette.accent` and `@palette.accent` all mean `accent`. */
    fun key(raw: String): String = raw.trim().removePrefix("@").removePrefix("palette.")

    /**
     * The colour [token] shows on [slideId] with theme [themeName] of [document], or `null` when
     * the token is unknown.
     */
    fun swatch(document: DeckDocument, themeName: String?, slideId: String?, token: String): Color? {
        val themeKey = themeName?.takeIf { it in document.themes } ?: document.defaultTheme?.takeIf { it in document.themes }
            ?: document.themes.keys.firstOrNull()
        val theme = themeKey?.let { document.themes[it] }
        val palette = slideId
            ?.let { id -> document.slides.firstOrNull { it.id == id } }
            ?.let { ZoomNavigation.drawnPalette(it, document) }
        val base = theme?.let(::baseColors) ?: DeckThemes.StageDarkColors
        return resolve(key(token), theme?.colors.orEmpty(), palette, base, depth = 0)
    }

    /**
     * Looks up what a literal or a token shows with [theme] on a slide with [palette], or `null`
     * when it is unknown. One resolver serves many lookups: the theme's base colours are read once.
     */
    fun resolver(theme: DeckThemeSpec, palette: SlidePaletteSpec? = null): (String) -> Color? {
        val base = baseColors(theme)
        return { raw -> resolve(key(raw), theme.colors, palette, base, depth = 0) }
    }

    /** Like resolveDeckTheme: a theme's code scheme replaces the preset's code colours. */
    private fun baseColors(theme: DeckThemeSpec): DeckColors {
        val isLight = isLightThemePreset(theme.preset)
        val preset = if (isLight) DeckThemes.KeynoteLightColors else DeckThemes.StageDarkColors
        return preset.copy(code = DeckCodePalette.fromScheme(resolveDeckCodeScheme(theme, isLight)))
    }

    private fun resolve(
        key: String,
        themeColors: Map<String, String>,
        palette: SlidePaletteSpec?,
        base: DeckColors,
        depth: Int,
        themeLevel: Boolean = false,
    ): Color? {
        // The renderer's literal syntax (`#F80`, `rgb(...)`, ...), so theme and palette values read the same.
        // Literals come before the depth guard: the renderer parses the value a token maps to before it
        // follows another hop, so only token hops count against the limit.
        ColorLiterals.parse(key)?.let { return it }
        if (depth > 3) return null
        val fromPalette = when (key) {
            "canvas", "background" -> palette?.canvas
            "ink", "foreground" -> palette?.ink
            "mutedInk", "muted" -> palette?.mutedInk
            "accent" -> palette?.accent
            "surface" -> palette?.surface
            "border" -> palette?.border
            else -> null
        }
        // Like the renderer's resolveToken: a palette entry that resolves decides the colour, and every
        // alias keeps the slide palette while it is followed.
        if (fromPalette != null) resolve(key(fromPalette), themeColors, palette, base, depth + 1, themeLevel)?.let { return it }
        val aliases = when (key) {
            "codeBackground", "code.background" -> listOf("codeBackground", "code.background")
            "codeForeground", "code.foreground" -> listOf("codeForeground", "code.foreground")
            "code.functionCall", "code.function" -> listOf("code.functionCall", "code.function")
            "background" -> listOf("background", "canvas")
            "canvas" -> listOf("canvas", "background")
            "foreground" -> listOf("foreground", "ink")
            "ink" -> listOf("ink", "foreground")
            "muted" -> listOf("muted", "mutedInk")
            "mutedInk" -> listOf("mutedInk", "muted")
            else -> listOf(key)
        }
        for (alias in aliases) {
            val raw = themeColors[alias] ?: continue
            resolve(key(raw), themeColors, palette, base, depth + 1, themeLevel)?.let { return it }
        }
        // The renderer's last step reads the resolved theme, where resolveDeckTheme has already
        // followed the theme's own `colors` for the token from depth 0 and without a slide palette.
        // That matters only when a chain above ran out of hops.
        if (!themeLevel) {
            val themeKey = when (key) {
                "background", "canvas" -> "canvas"
                "foreground", "ink" -> "ink"
                "muted", "mutedInk" -> "mutedInk"
                "codeBackground", "code.background" -> "codeBackground"
                "codeForeground", "code.foreground" -> "codeForeground"
                "code.function" -> "code.functionCall"
                else -> key
            }
            if (themeColors.isNotEmpty()) return resolve(themeKey, themeColors, null, base, depth = 0, themeLevel = true)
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
            "chipBackground" -> base.chipBackground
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
