package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import dev.bnorm.storyboard.layout.decorated.DecorationScope
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.LoupeBitmapSampling
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.LoupeShapes
import dev.sebastiano.ciacola.effects.GlassLoupeBitmapSampling
import dev.sebastiano.ciacola.effects.GlassLoupeEmergence
import dev.sebastiano.ciacola.effects.GlassLoupeShape
import dev.sebastiano.ciacola.effects.GlassLoupeStage
import dev.sebastiano.ciacola.effects.MagnifierLoupeStage
import dev.sebastiano.ciacola.effects.glassOptics

/**
 * Renders a `loupe` node in its [LoupePayload.mode]: the Keynote-style callout (default) or the
 * in-place glass lens. Every renderer path (live, travelling, static overlay) goes through here so
 * both modes behave the same in magic moves and transitions.
 */
@Composable
internal fun DocumentLoupeStage(
    loupe: LoupePayload,
    progress: () -> Float,
    ctx: DocumentNodeRenderContext,
    modifier: Modifier,
    emergence: () -> GlassLoupeEmergence = { GlassLoupeEmergence.Resting },
    content: @Composable DecorationScope.() -> Unit,
) {
    val density = LocalDensity.current
    val style = ctx.theme.styles.loupe
    val lensBg = when (val fill = loupe.lensFill) {
        is Fill.Solid -> ctx.colorResolver.resolve(fill.color, Color.Unspecified)
        else -> Color.Unspecified
    }
    if (!loupe.isGlass) {
        MagnifierLoupeStage(
            targetKey = loupe.target,
            progress = progress,
            modifier = modifier,
            loupeAlignment = parseBoxAlignment(loupe.align ?: "centerEnd"),
            loupeDiameter = loupe.diameter?.toStageDp(density) ?: style.diameter,
            zoom = loupe.resolvedZoom.toFloat(),
            lensBackgroundColor = lensBg,
            content = content,
        )
        return
    }
    val resting = style.glassOptics()
    val optics = resting.copy(
        thickness = loupe.thickness?.toFloat() ?: resting.thickness,
        ior = loupe.ior?.toFloat() ?: resting.ior,
        dispersion = loupe.dispersion?.toFloat() ?: resting.dispersion,
        lift = (loupe.lift ?: 0.0).toFloat(),
    )
    val anchor = loupe.anchor?.let { Offset(it.x.toFloat(), it.y.toFloat()) }
    // Lift drives size and zoom unless the author pinned them. The document model owns the glass
    // defaults so change builds can hand over between lift-driven and explicit values smoothly.
    val lensWidth = loupe.resolvedSize.toStageDp(density)
    GlassLoupeStage(
        targetKey = loupe.target,
        progress = progress,
        modifier = modifier,
        anchorInStage = { anchor },
        lensWidth = { lensWidth },
        shape = if (loupe.shape == LoupeShapes.ROUNDED_RECT) GlassLoupeShape.RoundedRect else GlassLoupeShape.Circle,
        aspectRatio = loupe.aspectRatio?.toFloat() ?: style.glassAspectRatio,
        cornerRadius = loupe.cornerRadius?.toStageDp(density) ?: style.glassCornerRadius,
        zoom = { loupe.resolvedZoom.toFloat() },
        maxZoom = loupe.resolvedMaxZoom.toFloat(),
        bitmapSampling = if (loupe.bitmapSampling == LoupeBitmapSampling.NEAREST) {
            GlassLoupeBitmapSampling.Nearest
        } else {
            GlassLoupeBitmapSampling.Smooth
        },
        lensBackgroundColor = lensBg,
        optics = { optics },
        emergence = emergence,
        content = content,
    )
}
