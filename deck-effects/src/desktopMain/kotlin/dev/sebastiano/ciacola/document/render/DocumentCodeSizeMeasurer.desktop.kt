package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.bnorm.storyboard.BasicCode
import dev.bnorm.storyboard.State
import dev.bnorm.storyboard.buildDiffList
import dev.bnorm.storyboard.content
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.drawn
import kotlin.math.max
import kotlin.math.roundToInt

/** How large a code payload draws, in document units. */
fun interface DocumentCodeSizeMeasurer {
    /** The size that all of [payload] needs in a frame [frameWidth] document units wide, the padding of its card included. */
    fun sizeAt(payload: CodePayload, frameWidth: Double): Size
}

/**
 * A [DocumentCodeSizeMeasurer] that styles code exactly as [WarpCodeAdapter] does (theme role, the deck's fonts, the
 * padding of the card and the `shrinkToWidth` fit) and measures it at the stage's base density, where one pixel is
 * one document unit. Like [documentTextHeightMeasurer], it needs no window.
 */
fun documentCodeSizeMeasurer(
    document: DeckDocument,
    fontResolverHandle: Any?,
    themeName: String? = null,
): DocumentCodeSizeMeasurer {
    val themeSpec = resolveActiveThemeSpec(document, themeName)
    val theme = resolveDeckTheme(document, themeName)
    val colorResolver = DocumentColorResolver(themeSpec = themeSpec, baseTheme = theme, fontResolverHandle = fontResolverHandle)
    val density = Density(DocumentRenderConfig().baseDensity)
    val cardPadding = drawnCodeCard(theme, density.density).padding ?: PaddingSpec()
    val textMeasurer = TextMeasurer(
        defaultFontFamilyResolver = createFontFamilyResolver(),
        defaultDensity = density,
        defaultLayoutDirection = LayoutDirection.Ltr,
    )
    return DocumentCodeSizeMeasurer { payload, frameWidth ->
        val padding = (payload.surface?.padding ?: cardPadding).drawn()
        val language = resolveWarpLanguage(payload.language)
        val block = BasicCode(payload.value)
        val code = buildDiffList(listOf(block, block), listOf(language, language)).last()
        val style = computeFittedCodeStyle(
            diffList = listOf(code),
            baseStyle = resolveDocumentCodeTextStyle(theme, colorResolver, payload.fit, density, fontResolverHandle),
            fit = payload.fit,
            innerMaxWidthPx = (frameWidth - padding.left - padding.right).roundToInt().coerceAtLeast(1),
            textMeasurer = textMeasurer,
        )
        var width = 0
        var height = 0
        for (row in code.rows) {
            // Each token is a text of its own, as on the stage. An empty row is as high as a space.
            val tokens = row.filter { it != State.Empty }.map { it.content() to style.merge(it.docResolveColorToken().docStyleIn(theme.colors.code)) }
                .ifEmpty { listOf(" " to style) }
                .map { (text, tokenStyle) -> textMeasurer.measure(text, tokenStyle, softWrap = false, maxLines = 1).size }
            if (row.isNotEmpty()) width = max(width, tokens.sumOf { it.width })
            height += tokens.maxOf { it.height }
        }
        Size(
            width = (width + padding.left + padding.right).toFloat(),
            height = (height + padding.top + padding.bottom).toFloat(),
        )
    }
}
