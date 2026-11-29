package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.graphics.asSkiaPath
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParticleFieldSpec
import kotlin.math.ceil

internal actual fun particleTextTargets(
    field: ParticleFieldSpec,
    particlesNode: NodeSpec,
    ctx: DocumentNodeRenderContext,
    fontFamilyResolver: Any?,
): FloatArray? {
    val targetId = field.target ?: return null
    val resolver = fontFamilyResolver as? FontFamily.Resolver ?: return null
    val textNode = findSlideNode(ctx.slide.nodes, targetId) ?: return null
    val payload = textNode.text ?: return null
    val frame = textNode.frame
    // Measure in slide units: one unit per pixel at density 1.
    val density = Density(1f, 1f)
    val padding = payload.surface?.padding
    val maxWidth = ((frame?.w ?: ctx.stageSize.width.toDouble()) - (padding?.let { it.left + it.right } ?: 0.0))
        .coerceAtLeast(1.0)
    val layout = measureDocumentTextLayoutForAudit(
        payload = payload,
        document = ctx.document,
        theme = ctx.theme,
        colorResolver = ctx.colorResolver,
        fontResolver = ctx.fontResolverHandle as? DeckFontResolver,
        density = density,
        measurer = TextMeasurer(resolver, density, LayoutDirection.Ltr, cacheSize = 0),
        maxWidthPx = ceil(maxWidth).toInt(),
    )
    val text = layout.layoutInput.text.text
    if (text.isEmpty()) return FloatArray(0)
    val outline = layout.getPathForRange(0, text.length).asSkiaPath()
    val offsetX = ((frame?.x ?: 0.0) + (padding?.left ?: 0.0) - (particlesNode.frame?.x ?: 0.0)).toFloat()
    val offsetY = ((frame?.y ?: 0.0) + (padding?.top ?: 0.0) - (particlesNode.frame?.y ?: 0.0)).toFloat()
    return sampleInside(outline, (field.spacing ?: DEFAULT_SPACING).toFloat().coerceAtLeast(1f), offsetX, offsetY)
}

/** Grid points [spacing] apart inside [outline], shifted by ([dx], [dy]). */
internal fun sampleInside(outline: org.jetbrains.skia.Path, spacing: Float, dx: Float, dy: Float): FloatArray {
    val bounds = outline.bounds
    val out = ArrayList<Float>()
    var y = bounds.top + spacing / 2f
    while (y < bounds.bottom) {
        var x = bounds.left + spacing / 2f
        while (x < bounds.right) {
            if (outline.contains(x, y)) {
                out += x + dx
                out += y + dy
            }
            x += spacing
        }
        y += spacing
    }
    return out.toFloatArray()
}

private const val DEFAULT_SPACING = 6.0
