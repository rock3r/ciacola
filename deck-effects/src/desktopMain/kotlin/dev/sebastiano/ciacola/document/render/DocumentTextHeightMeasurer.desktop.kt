package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.math.roundToInt

/** How tall a text payload lays out in a frame of a given width, in document units. */
fun interface DocumentTextHeightMeasurer {
    /** The height of [payload] in a frame [frameWidth] document units wide, its surface padding included. */
    fun heightAt(payload: TextPayload, frameWidth: Double): Double
}

/**
 * A [DocumentTextHeightMeasurer] that styles text exactly as the stage does (theme role, theme
 * override, the payload's own values and the deck's fonts) and measures it at the stage's base
 * density, where one pixel is one document unit.
 */
@Composable
fun rememberDocumentTextHeightMeasurer(document: DeckDocument, fontsDir: String? = null): DocumentTextHeightMeasurer {
    val textMeasurer = rememberTextMeasurer()
    val fontResolverHandle = rememberDocumentFontResolverHandle(document, fontsDir)
    return remember(document.themes, document.defaultTheme, fontResolverHandle, textMeasurer) {
        val themeSpec = resolveActiveThemeSpec(document)
        val theme = resolveDeckTheme(document)
        val colorResolver = DocumentColorResolver(themeSpec = themeSpec, baseTheme = theme, fontResolverHandle = fontResolverHandle)
        val density = Density(DocumentRenderConfig().baseDensity)
        DocumentTextHeightMeasurer { payload, frameWidth ->
            val padding = payload.surface?.padding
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
            val layout = textMeasurer.measure(
                text = styled.text,
                style = styled.style,
                constraints = Constraints(maxWidth = innerWidth),
                density = density,
            )
            layout.size.height + (padding?.top ?: 0.0) + (padding?.bottom ?: 0.0)
        }
    }
}
