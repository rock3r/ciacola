package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParticleFieldSpec
import dev.sebastiano.ciacola.document.autofitFrameHeight
import kotlin.math.ceil
import kotlin.math.roundToInt
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas as SkiaCanvas

internal actual fun particleTextTargets(
    field: ParticleFieldSpec,
    particlesNode: NodeSpec,
    ctx: DocumentNodeRenderContext,
    fontFamilyResolver: Any?,
): FloatArray? {
    val targetId = field.target ?: return null
    val resolver = fontFamilyResolver as? FontFamily.Resolver ?: return null
    val textNode = findSlideNode(ctx.slide.nodes, targetId) ?: return null
    val placed = placedTextLayout(textNode, ctx, resolver) ?: return null
    val layout = placed.layout
    val text = layout.layoutInput.text.text
    if (text.isEmpty()) return FloatArray(0)
    // Both positions in slide coordinates, so a target in another container still lines up.
    val (textX, textY) = slideOrigin(ctx.slide.nodes, targetId) ?: ((textNode.frame?.x ?: 0.0) to (textNode.frame?.y ?: 0.0))
    val (systemX, systemY) = slideOrigin(ctx.slide.nodes, particlesNode.id)
        ?: ((particlesNode.frame?.x ?: 0.0) to (particlesNode.frame?.y ?: 0.0))
    val offsetX = (textX + placed.left - systemX).toFloat()
    val offsetY = (textY + placed.top - systemY).toFloat()
    return sampleGlyphs(layout, (field.spacing ?: DEFAULT_SPACING).toFloat().coerceAtLeast(1f), offsetX, offsetY)
}

/** A text laid out in slide units, and where that [layout] starts inside its node's frame. */
internal class PlacedTextLayout(val layout: TextLayoutResult, val left: Double, val top: Double)

/**
 * Lays [textNode]'s text out as the stage draws it: shrunk when it shrinks to fit its frame, inside
 * its surface padding, and moved down when a text area aligns it to the middle or the bottom.
 * `null` when the node has no text.
 */
internal fun placedTextLayout(textNode: NodeSpec, ctx: DocumentNodeRenderContext, fontFamilyResolver: FontFamily.Resolver): PlacedTextLayout? {
    val authored = textNode.text ?: return null
    val frame = textNode.frame
    // Measure in slide units: one unit per pixel at density 1.
    val density = Density(1f, 1f)
    val outerWidth = resolveStackChildMaxWidthPx(textNode, ctx.stageSize.width.roundToInt())
    val payload = textNode.autofitFrameHeight?.let { height ->
        val themeSpec = ctx.colorResolver.themeSpec
        documentTextFitter(
            theme = ctx.theme,
            themeTypography = (themeSpec ?: resolveActiveThemeSpec(ctx.document))?.typography.orEmpty(),
            colorResolver = ctx.colorResolver,
            fontResolverHandle = ctx.fontResolverHandle,
            styleDensity = density,
            measureDensity = density,
            fontFamilyResolver = fontFamilyResolver,
            layoutDirection = LayoutDirection.Ltr,
        ).fit(authored, outerWidth.toDouble(), height)
    } ?: authored
    val padding = payload.surface?.padding
    val maxWidth = textContentMaxWidth(textNode, ctx)
    val layout = measureDocumentTextLayoutForAudit(
        payload = payload,
        document = ctx.document,
        theme = ctx.theme,
        colorResolver = ctx.colorResolver,
        fontResolver = ctx.fontResolverHandle as? DeckFontResolver,
        density = density,
        measurer = TextMeasurer(fontFamilyResolver, density, LayoutDirection.Ltr, cacheSize = 0),
        maxWidthPx = ceil(maxWidth).toInt(),
        // An explicit width is also the layout's minimum on stage, which places aligned lines.
        minWidthPx = if (frame?.w != null) ceil(maxWidth).toInt() else 0,
    )
    val align = payload.textAreaVerticalAlignment()
    val frameHeight = frame?.h
    val alignedY = if (align == null || frameHeight == null) {
        0
    } else {
        val space = (frameHeight - (padding?.top ?: 0.0) - (padding?.bottom ?: 0.0)).roundToInt().coerceAtLeast(0)
        // Text taller than its frame starts at the top, as on stage.
        align.align(layout.size.height.coerceAtMost(space), space)
    }
    return PlacedTextLayout(layout, left = padding?.left ?: 0.0, top = (padding?.top ?: 0.0) + alignedY)
}

/**
 * The width [textNode]'s text wraps at on stage, in slide units: its frame width, or what the stage
 * leaves right of its `x` (as [resolveStackChildMaxWidthPx] gives a stage child), less its surface
 * padding.
 */
internal fun textContentMaxWidth(textNode: NodeSpec, ctx: DocumentNodeRenderContext): Double {
    val padding = textNode.text?.surface?.padding
    val outer = resolveStackChildMaxWidthPx(textNode, ctx.stageSize.width.roundToInt()).toDouble()
    return (outer - (padding?.let { it.left + it.right } ?: 0.0)).coerceAtLeast(1.0)
}

/**
 * Grid points [spacing] apart that land on [layout]'s glyphs, shifted by ([dx], [dy]). The text is
 * rasterised in one opaque colour (its own colour and opacity do not matter) and sampled where the
 * glyph coverage is at least half, so the points form the letters themselves: spaces and counters
 * stay empty.
 */
internal fun sampleGlyphs(source: TextLayoutResult, spacing: Float, dx: Float, dy: Float): FloatArray {
    val layout = glyphsOnly(source)
    val w = ceil(layout.size.width.toDouble()).toInt()
    val h = ceil(layout.size.height.toDouble()).toInt()
    if (w <= 0 || h <= 0) return FloatArray(0)
    val bitmap = Bitmap()
    try {
        bitmap.allocN32Pixels(w, h)
        bitmap.erase(0)
        layout.multiParagraph.paint(SkiaCanvas(bitmap).asComposeCanvas(), color = Color.Black)
        val out = ArrayList<Float>()
        var y = spacing / 2f
        while (y < h) {
            var x = spacing / 2f
            while (x < w) {
                if ((bitmap.getColor(x.toInt(), y.toInt()) ushr 24) >= COVERAGE_THRESHOLD) {
                    out += x + dx
                    out += y + dy
                }
                x += spacing
            }
            y += spacing
        }
        return out.toFloatArray()
    } finally {
        bitmap.close()
    }
}

private const val COVERAGE_THRESHOLD = 128

/**
 * [layout] measured again without backgrounds, decorations (underline, strikethrough) and shadows,
 * which would otherwise paint where there are no letters; the same layout when it has none.
 */
private fun glyphsOnly(layout: TextLayoutResult): TextLayoutResult {
    val input = layout.layoutInput
    val spans = input.text.spanStyles
    fun SpanStyle.paintsBeyondGlyphs() = background.isSpecified || (textDecoration != null && textDecoration != TextDecoration.None) || shadow != null
    if (spans.none { it.item.paintsBeyondGlyphs() } && !input.style.toSpanStyle().paintsBeyondGlyphs()) return layout
    val text = AnnotatedString(
        text = input.text.text,
        spanStyles = spans.map { AnnotatedString.Range(it.item.copy(background = Color.Unspecified, textDecoration = TextDecoration.None, shadow = null), it.start, it.end) },
        paragraphStyles = input.text.paragraphStyles,
    )
    return TextMeasurer(input.fontFamilyResolver, input.density, input.layoutDirection, cacheSize = 0).measure(
        text = text,
        style = input.style.copy(background = Color.Unspecified, textDecoration = TextDecoration.None, shadow = null),
        overflow = input.overflow,
        softWrap = input.softWrap,
        maxLines = input.maxLines,
        placeholders = input.placeholders,
        constraints = input.constraints,
    )
}

private const val DEFAULT_SPACING = 6.0
