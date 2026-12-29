package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.document.drawn
import dev.sebastiano.ciacola.theme.DeckTheme
import kotlin.math.roundToInt

/**
 * "Shrink text to fit" for text areas: the payload a text area renders so that its text fits the
 * frame height. The stored payload never changes; this runs at render time.
 */
fun interface DocumentTextFitter {
    /**
     * [payload] at the largest scale, never above 1, whose text fits [frameHeight] in a frame
     * [frameWidth] wide (document units, surface padding included). Returns [payload] itself when it
     * already fits.
     */
    fun fit(payload: TextPayload, frameWidth: Double, frameHeight: Double): TextPayload
}

/** The smallest scale "Shrink text to fit" goes down to, so an empty frame never hides the text. */
const val MIN_AUTOFIT_SCALE = 0.05

/**
 * A [DocumentTextFitter] that styles and measures text exactly like
 * [documentTextHeightMeasurer]. It searches the font scale with a fixed number of halving steps,
 * so the cost per fit is bounded, and it remembers the last answer for each input.
 */
fun documentTextFitter(
    document: DeckDocument,
    fontResolverHandle: Any?,
    themeName: String? = null,
    density: Density = Density(DocumentRenderConfig().baseDensity),
): DocumentTextFitter {
    val themeSpec = resolveActiveThemeSpec(document, themeName)
    val theme = resolveDeckTheme(document, themeName)
    val colorResolver = DocumentColorResolver(themeSpec = themeSpec, baseTheme = theme, fontResolverHandle = fontResolverHandle)
    return documentTextFitter(
        theme = theme,
        themeTypography = themeSpec?.typography.orEmpty(),
        colorResolver = colorResolver,
        fontResolverHandle = fontResolverHandle,
        styleDensity = density,
        measureDensity = density,
        fontFamilyResolver = createFontFamilyResolver(),
        layoutDirection = LayoutDirection.Ltr,
    )
}

/**
 * A [DocumentTextFitter] that takes every styling and measuring input from the render path: the
 * [theme], [themeTypography] and [colorResolver] the text is drawn with, the [styleDensity] it is
 * styled with, and the [measureDensity] (font scale included), [fontFamilyResolver] and
 * [layoutDirection] it is laid out with. So the fit measures the text that renders.
 */
internal fun documentTextFitter(
    theme: DeckTheme,
    themeTypography: Map<String, TextStyleOverride>,
    colorResolver: DocumentColorResolver,
    fontResolverHandle: Any?,
    styleDensity: Density,
    measureDensity: Density,
    fontFamilyResolver: FontFamily.Resolver,
    layoutDirection: LayoutDirection,
): DocumentTextFitter {
    val density = styleDensity
    val fontResolver = fontResolverHandle as? DeckFontResolver
    val textMeasurer = TextMeasurer(
        defaultFontFamilyResolver = fontFamilyResolver,
        defaultDensity = measureDensity,
        defaultLayoutDirection = layoutDirection,
    )
    fun styled(payload: TextPayload, innerWidth: Int) = buildStyledTextV2(
        payload = payload,
        theme = theme,
        themeTypography = themeTypography,
        colorResolver = colorResolver,
        fontResolver = fontResolver,
        density = density,
        maxWidthPx = innerWidth,
        disableLigatures = false,
    )
    fun heightOf(payload: TextPayload, frameWidth: Double): Double {
        val padding = payload.surface?.padding?.drawn()
        val innerWidth = (frameWidth - (padding?.left ?: 0.0) - (padding?.right ?: 0.0)).roundToInt().coerceAtLeast(1)
        val s = styled(payload, innerWidth)
        val layout = textMeasurer.measure(text = s.text, style = s.style, constraints = Constraints(maxWidth = innerWidth), density = measureDensity)
        return layout.size.height + (padding?.top ?: 0.0) + (padding?.bottom ?: 0.0)
    }
    val cache = HashMap<Triple<TextPayload, Double, Double>, TextPayload>()
    return DocumentTextFitter { payload, frameWidth, frameHeight ->
        val key = Triple(payload, frameWidth, frameHeight)
        cache[key]?.let { return@DocumentTextFitter it }
        val result = if (heightOf(payload, frameWidth) <= frameHeight + FIT_TOLERANCE) {
            payload
        } else {
            val base = styled(payload, frameWidth.roundToInt().coerceAtLeast(1)).style
            val metrics = BaseMetrics(
                sizeUnits = base.fontSize.toUnits(density),
                lineHeightUnits = base.lineHeight.toUnits(density),
                trackingUnits = base.letterSpacing.toUnits(density),
                lineHeightEm = base.lineHeight.takeIf { it.isEm }?.value?.toDouble(),
            )
            var lo = MIN_AUTOFIT_SCALE
            var hi = 1.0
            repeat(FIT_STEPS) {
                val mid = (lo + hi) / 2.0
                if (heightOf(payload.scaledForFit(mid, metrics), frameWidth) <= frameHeight + FIT_TOLERANCE) lo = mid else hi = mid
            }
            payload.scaledForFit(lo, metrics)
        }
        if (cache.size > MAX_CACHE) cache.clear()
        cache[key] = result
        result
    }
}

/** The resolved base metrics of a payload, in document units (`null` when not given in units). */
internal data class BaseMetrics(
    val sizeUnits: Double?,
    val lineHeightUnits: Double?,
    val trackingUnits: Double?,
    val lineHeightEm: Double? = null,
)

private fun TextUnit.toUnits(density: Density): Double? = if (isSp) value.toDouble() * density.density else null

/**
 * [this] payload with every absolute size multiplied by [scale]: the font size, an absolute line
 * height, tracking, and each run's size and tracking. Relative values (an `em` line height, a
 * baseline shift) scale with the font by themselves. Surface padding does not scale.
 */
internal fun TextPayload.scaledForFit(scale: Double, base: BaseMetrics): TextPayload {
    val size = base.sizeUnits ?: return this
    // An explicit size drops the theme's line height, so keep it as a multiplier of the size.
    val authoredLineHeight = lineHeight
    val lineHeight = when {
        authoredLineHeight != null && authoredLineHeight < 6.0 -> authoredLineHeight
        base.lineHeightUnits != null -> base.lineHeightUnits / size
        base.lineHeightEm != null -> base.lineHeightEm
        else -> null
    }
    val value = when (val v = value) {
        is RichTextValue.Plain -> v
        is RichTextValue.Runs -> RichTextValue.Runs(
            v.runs.map { run -> run.copy(size = run.size?.times(scale), tracking = run.tracking?.times(scale)) },
        )
    }
    return copy(
        value = value,
        size = size * scale,
        lineHeight = lineHeight,
        tracking = base.trackingUnits?.times(scale) ?: tracking,
    )
}

/** [payload] fitted to [frame]. [liveWidthPx] is the wrap width for a frame that has none. */
private fun DocumentTextFitter.fitIn(payload: TextPayload, frame: TextFitFrame?, liveWidthPx: Int): TextPayload {
    val width = frame?.widthPx ?: liveWidthPx
    return if (frame == null || width == Int.MAX_VALUE) payload else fit(payload, width.toDouble(), frame.height)
}

/** This morph with each side fitted to its own frame, or a resting text when both sides fit alike. */
private fun DocumentTextRenderState.Morph.fitted(fitter: DocumentTextFitter, liveWidthPx: Int): DocumentTextRenderState {
    val fittedFrom = fitter.fitIn(from, fromFit, liveWidthPx)
    val fittedTo = fitter.fitIn(to, toFit, liveWidthPx)
    val rest = restIfSameFit
    return when {
        rest != null && fittedFrom == fittedTo -> rest.copy(payload = fittedTo)
        fittedFrom === from && fittedTo === to -> this
        else -> copy(from = fittedFrom, to = fittedTo)
    }
}

/**
 * [renderState], with the text of a text area that shrinks to fit scaled down to fit its frame.
 *
 * A text at rest, and a text that builds in, out or for emphasis, fits [autofitHeight], so the text
 * has the same size and line breaks when the build ends. The pieces of a build keep their timing:
 * the planner and the renderer both find them in the characters of the text, not in its line breaks.
 * A morph fits each side to that side's own frame ([DocumentTextRenderState.Morph.fromFit]). These
 * frames do not move, so the fitter answers from its cache on every frame after the first.
 * Texts that do not shrink pass through unchanged.
 *
 * When [autofitHeightProvider] is set, it replaces [autofitHeight], and [maxWidthPxProvider]
 * replaces [maxWidthPx]. Both are read each time the state is read, so a change build that
 * changes the frame refits the text while it plays, not when the step settles.
 */
@Composable
internal fun rememberAutofitRenderState(
    renderState: () -> DocumentTextRenderState,
    theme: DeckTheme,
    themeTypography: Map<String, TextStyleOverride>,
    colorResolver: DocumentColorResolver,
    fontResolverHandle: Any?,
    density: Density,
    maxWidthPx: Int,
    autofitHeight: Double?,
    maxWidthPxProvider: (() -> Int)? = null,
    autofitHeightProvider: (() -> Double?)? = null,
): () -> DocumentTextRenderState {
    if (autofitHeightProvider == null && (autofitHeight == null || maxWidthPx == Int.MAX_VALUE)) return renderState
    // The fit styles and measures the text with the same inputs the renderer uses: the theme it
    // renders with (not the document's default theme), the scene density and font scale, and the
    // composition's font family resolver and layout direction.
    val measureDensity = LocalDensity.current
    val fontFamilyResolver = LocalFontFamilyResolver.current
    val layoutDirection = LocalLayoutDirection.current
    val fitter = remember(theme, themeTypography, colorResolver, fontResolverHandle, density, measureDensity, fontFamilyResolver, layoutDirection) {
        documentTextFitter(
            theme = theme,
            themeTypography = themeTypography,
            colorResolver = colorResolver,
            fontResolverHandle = fontResolverHandle,
            styleDensity = density,
            measureDensity = measureDensity,
            fontFamilyResolver = fontFamilyResolver,
            layoutDirection = layoutDirection,
        )
    }
    return remember(renderState, fitter, maxWidthPx, autofitHeight, maxWidthPxProvider, autofitHeightProvider) {
        {
            val state = renderState()
            fun liveWidthPx() = maxWidthPxProvider?.invoke() ?: maxWidthPx
            fun fitLive(payload: TextPayload): TextPayload {
                if (!payload.shrinksToFit) return payload
                val height = if (autofitHeightProvider != null) autofitHeightProvider() else autofitHeight
                return fitter.fitIn(payload, height?.let { TextFitFrame(widthPx = null, height = it) }, liveWidthPx())
            }
            when (state) {
                is DocumentTextRenderState.Rest -> fitLive(state.payload).let { if (it === state.payload) state else state.copy(payload = it) }
                is DocumentTextRenderState.Build -> fitLive(state.payload).let { if (it === state.payload) state else state.copy(payload = it) }
                is DocumentTextRenderState.Morph ->
                    if (state.fromFit == null && state.toFit == null) state else state.fitted(fitter, liveWidthPx())
            }
        }
    }
}

private const val FIT_STEPS = 12
private const val FIT_TOLERANCE = 0.5
private const val MAX_CACHE = 256
