package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.graphics.Color
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.SlidePaletteSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.theme.CodeCardStyle
import dev.sebastiano.ciacola.theme.DeckTheme

/**
 * The card that code without a `surface` draws, as a surface that a deck can store: theme colour names,
 * and lengths in document units. The stage renders a document unit as one pixel at [density], so the
 * lengths are right for a stage with that base density. Studio and every export use the default one.
 */
fun defaultCodeCard(
    style: CodeCardStyle = CodeCardStyle(),
    density: Float = DocumentRenderConfig().baseDensity,
): SurfaceSpec {
    val scale = density.toDouble()
    return SurfaceSpec(
        fill = Fill.Solid("codeBackground"),
        stroke = StrokeSpec(color = "border", width = style.borderWidth.value * scale),
        cornerRadius = style.cornerRadius.value * scale,
        padding = PaddingSpec(style.padding.value * scale),
    )
}

/** [defaultCodeCard] in the colours of [theme] itself: a slide palette does not change the default card. */
internal fun drawnCodeCard(theme: DeckTheme, density: Float): SurfaceSpec {
    val card = defaultCodeCard(theme.styles.codeCard, density)
    return card.copy(
        fill = Fill.Solid(colorToHexArgb(theme.colors.code.background)),
        stroke = card.stroke?.copy(color = colorToHexArgb(theme.colors.border)),
    )
}

/**
 * The default card to store in [document] for code on a slide that is drawn with each of [palettes]. It
 * draws the same as the default card with the theme [themeName]. A stored colour name follows the slide
 * palette and the default card does not, so a name that a palette changes is stored as the colour itself.
 */
fun codeCardToStore(document: DeckDocument, themeName: String?, palettes: List<SlidePaletteSpec>): SurfaceSpec {
    val theme = resolveDeckTheme(document, themeName)
    val themeSpec = resolveActiveThemeSpec(document, themeName)
    val resolvers = palettes.map { DocumentColorResolver(themeSpec, theme, it) }
    fun nameOrColor(name: String, drawn: Color): String {
        val hex = colorToHexArgb(drawn)
        val sameEverywhere = resolvers.all { resolver -> resolver.resolveToken(name)?.let(::colorToHexArgb) == hex }
        return if (sameEverywhere) name else if (drawn.alpha == 1f) "#" + hex.drop(3) else hex
    }
    val card = defaultCodeCard(theme.styles.codeCard)
    return card.copy(
        fill = Fill.Solid(nameOrColor("codeBackground", theme.colors.code.background)),
        stroke = card.stroke?.let { it.copy(color = nameOrColor(it.color, theme.colors.border)) },
    )
}
