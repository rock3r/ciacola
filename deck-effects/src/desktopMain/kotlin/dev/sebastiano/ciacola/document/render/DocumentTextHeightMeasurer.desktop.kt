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

/** How tall a text payload lays out in a frame of a given width, in document units. */
fun interface DocumentTextHeightMeasurer {
    /** The height of [payload] in a frame [frameWidth] document units wide, its surface padding included. */
    fun heightAt(payload: TextPayload, frameWidth: Double): Double

    /**
     * The measurer for [edited], a change of the document this one was made for. An edit can add the
     * font that its text uses, and this one does not know that font yet.
     */
    fun forDocument(edited: DeckDocument): DocumentTextHeightMeasurer = this
}

/** Measures in the theme [themeName] with the fonts of [document], which are in [fontsDir], and follows an edit that changes them. */
private class DocumentFontsTextHeightMeasurer(
    private val document: DeckDocument,
    private val fontsDir: String?,
    fontResolverHandle: Any?,
    private val themeName: String?,
) : DocumentTextHeightMeasurer {
    private val measurer = documentTextHeightMeasurer(document, fontResolverHandle, themeName)

    override fun heightAt(payload: TextPayload, frameWidth: Double): Double = measurer.heightAt(payload, frameWidth)

    override fun forDocument(edited: DeckDocument): DocumentTextHeightMeasurer =
        if (edited.fonts == document.fonts) {
            this
        } else {
            DocumentFontsTextHeightMeasurer(edited, fontsDir, createDocumentFontResolver(edited, fontsDir), themeName)
        }
}

/**
 * A [DocumentTextHeightMeasurer] that styles text exactly as the stage does (theme role, theme
 * override, the payload's own values and the deck's fonts) and measures it at the stage's base
 * density, where one pixel is one document unit. [themeName] is the theme on stage, or `null` for the deck's default.
 */
@Composable
fun rememberDocumentTextHeightMeasurer(
    document: DeckDocument,
    fontsDir: String? = null,
    themeName: String? = null,
): DocumentTextHeightMeasurer {
    val fontResolverHandle = rememberDocumentFontResolverHandle(document, fontsDir)
    return remember(document.themes, document.defaultTheme, themeName, fontResolverHandle) {
        DocumentFontsTextHeightMeasurer(document, fontsDir, fontResolverHandle, themeName)
    }
}

/**
 * The measurer behind [rememberDocumentTextHeightMeasurer]. It needs no window: its text measurer
 * gets its own font family resolver and the stage density instead of a window's composition locals,
 * because the Studio wires it in the application scope, above every window.
 */
fun documentTextHeightMeasurer(
    document: DeckDocument,
    fontResolverHandle: Any?,
    themeName: String? = null,
): DocumentTextHeightMeasurer {
    val themeSpec = resolveActiveThemeSpec(document, themeName)
    val theme = resolveDeckTheme(document, themeName)
    val colorResolver = DocumentColorResolver(themeSpec = themeSpec, baseTheme = theme, fontResolverHandle = fontResolverHandle)
    val density = Density(DocumentRenderConfig().baseDensity)
    val textMeasurer = TextMeasurer(
        defaultFontFamilyResolver = createFontFamilyResolver(),
        defaultDensity = density,
        defaultLayoutDirection = LayoutDirection.Ltr,
    )
    return DocumentTextHeightMeasurer { payload, frameWidth ->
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
        val layout = textMeasurer.measure(
            text = styled.text,
            style = styled.style,
            constraints = Constraints(maxWidth = innerWidth),
            density = density,
        )
        layout.size.height + (padding?.top ?: 0.0) + (padding?.bottom ?: 0.0)
    }
}
