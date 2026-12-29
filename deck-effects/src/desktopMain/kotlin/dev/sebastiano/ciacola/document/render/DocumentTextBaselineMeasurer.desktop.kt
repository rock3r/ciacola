package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.drawn
import kotlin.math.roundToInt

/** First and last line baselines of a text payload, measured from the top of its frame, in document units. */
data class DocumentTextBaselines(val first: Double, val last: Double)

/** Where the baselines of a text payload sit inside a frame of a given width. */
fun interface DocumentTextBaselineMeasurer {
    /** The baselines of [payload] in a frame [frameWidth] document units wide, its surface top padding included. */
    fun baselinesAt(payload: TextPayload, frameWidth: Double): DocumentTextBaselines?

    /**
     * [payload], a text that shrinks to fit, at the size the stage draws it in a frame [frameWidth] by
     * [frameHeight], or `null` when this measurer cannot tell.
     */
    fun fitted(payload: TextPayload, frameWidth: Double, frameHeight: Double): TextPayload? = null
}

/**
 * A [DocumentTextBaselineMeasurer] that styles text exactly as the stage does, like
 * [rememberDocumentTextHeightMeasurer], and reads the first and last baselines from the text layout.
 */
@Composable
fun rememberDocumentTextBaselineMeasurer(
    document: DeckDocument,
    fontsDir: String? = null,
    themeName: String? = null,
): DocumentTextBaselineMeasurer {
    val fontResolverHandle = rememberDocumentFontResolverHandle(document, fontsDir)
    return remember(document.themes, document.defaultTheme, themeName, fontResolverHandle) {
        documentTextBaselineMeasurer(document, fontResolverHandle, themeName)
    }
}

/**
 * The measurer behind [rememberDocumentTextBaselineMeasurer]. Its baselines are those of text at the top of its
 * frame, below the surface padding: [textAreaTop] says how far a middle or bottom aligned text moves down.
 */
fun documentTextBaselineMeasurer(
    document: DeckDocument,
    fontResolverHandle: Any?,
    themeName: String? = null,
): DocumentTextBaselineMeasurer {
    val themeSpec = resolveActiveThemeSpec(document, themeName)
    val theme = resolveDeckTheme(document, themeName)
    val colorResolver = DocumentColorResolver(themeSpec = themeSpec, baseTheme = theme, fontResolverHandle = fontResolverHandle)
    val density = Density(DocumentRenderConfig().baseDensity)
    val textMeasurer = TextMeasurer(
        defaultFontFamilyResolver = createFontFamilyResolver(),
        defaultDensity = density,
        defaultLayoutDirection = LayoutDirection.Ltr,
    )
    fun baselines(payload: TextPayload, frameWidth: Double): DocumentTextBaselines? {
        val padding = payload.surface?.padding?.drawn()
        val innerWidth = (frameWidth - (padding?.left ?: 0.0) - (padding?.right ?: 0.0)).roundToInt().coerceAtLeast(1)
        val styled = buildStyledTextV2(
            payload = payload,
            theme = theme,
            themeTypography = themeSpec?.typography.orEmpty(),
            colorResolver = colorResolver,
            fontResolver = fontResolverHandle as? DeckFontResolver,
            density = density,
            maxWidthPx = innerWidth,
            disableLigatures = false,
        )
        if (styled.text.isEmpty()) return null
        val layout = textMeasurer.measure(
            text = styled.text,
            style = styled.style,
            constraints = Constraints(maxWidth = innerWidth),
            density = density,
        )
        val top = padding?.top ?: 0.0
        return DocumentTextBaselines(first = top + layout.firstBaseline, last = top + layout.lastBaseline)
    }
    // It remembers its answers, so a text is fitted once and not at every drag.
    val fitter by lazy(LazyThreadSafetyMode.NONE) { documentTextFitter(document, fontResolverHandle, themeName) }
    return object : DocumentTextBaselineMeasurer {
        override fun baselinesAt(payload: TextPayload, frameWidth: Double) = baselines(payload, frameWidth)

        override fun fitted(payload: TextPayload, frameWidth: Double, frameHeight: Double) = fitter.fit(payload, frameWidth, frameHeight)
    }
}
