package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalDensity
import dev.bnorm.storyboard.layout.decorated.DecorationScope
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.LoupeBitmapSampling
import dev.sebastiano.ciacola.document.LoupeCallout
import dev.sebastiano.ciacola.document.LoupeGlass
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.LoupeShapes
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.parseBoxAlignment
import dev.sebastiano.ciacola.effects.GlassLoupeBitmapSampling
import dev.sebastiano.ciacola.effects.GlassLoupeEmergence
import dev.sebastiano.ciacola.effects.GlassLoupeShape
import dev.sebastiano.ciacola.effects.GlassLoupeStage
import dev.sebastiano.ciacola.effects.LocalStageAnchorRegistry
import dev.sebastiano.ciacola.effects.MagnifierLoupeStage
import dev.sebastiano.ciacola.effects.glassOptics

/** The node [nodeId] that a loupe magnifies, and the [scope] in which the loupe looks for it. */
@Immutable
internal data class LoupeTarget(val scope: DecorationScope, val nodeId: String)

/** Reports the node [nodeId] to every loupe around it that magnifies it: loupes can be nested. */
internal fun Modifier.decorateLoupeTarget(targets: List<LoupeTarget>, nodeId: String): Modifier {
    var modifier = this
    for (target in targets) {
        if (target.nodeId == nodeId) modifier = with(target.scope) { modifier.decorate(nodeId) }
    }
    return modifier
}

/**
 * True when [node] is a glass loupe or holds one at any depth. Its lens can reach past the node frame,
 * so a fade on such a node must not use a translucent graphics layer, which would cut the lens to the
 * frame (see [unboundedFade]).
 */
internal fun containsGlassLoupe(node: NodeSpec): Boolean =
    node.loupe?.isGlass == true || node.children.any(::containsGlassLoupe)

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
    loupeProvider: (() -> LoupePayload)? = null,
    onLens: ((outline: Path?, coordinates: LayoutCoordinates?) -> Unit)? = null,
    content: @Composable DecorationScope.() -> Unit,
) {
    val density = LocalDensity.current
    val style = ctx.theme.styles.loupe
    val anchors = LocalStageAnchorRegistry.current
    val targetMotion: () -> Unit = {
        // A Magic Move drives the travelling target with the loupe itself.
        loupeProvider?.invoke()
        anchors?.readMotionOf(loupe.target)
    }
    val lensBg = when (val fill = loupe.lensFill) {
        is Fill.Solid -> ctx.colorResolver.resolve(fill.color, Color.Unspecified)
        else -> Color.Unspecified
    }
    val lensBgProvider: (() -> Color)? = if (loupeProvider != null) {
        {
            when (val fill = loupeProvider().lensFill) {
                is Fill.Solid -> ctx.colorResolver.resolve(fill.color, Color.Unspecified)
                else -> Color.Unspecified
            }
        }
    } else {
        null
    }
    if (!loupe.isGlass) {
        MagnifierLoupeStage(
            targetKey = loupe.target,
            progress = progress,
            modifier = modifier,
            loupeAlignment = parseBoxAlignment(loupe.align ?: "centerEnd"),
            loupeDiameter = (loupe.diameter ?: LoupeCallout.DEFAULT_DIAMETER).toStageDp(density),
            zoom = loupe.resolvedZoom.toFloat(),
            lensBackgroundColor = lensBg,
            zoomProvider = if (loupeProvider != null) ({ loupeProvider().resolvedZoom.toFloat() }) else null,
            loupeDiameterProvider = if (loupeProvider != null) ({ (loupeProvider().diameter ?: LoupeCallout.DEFAULT_DIAMETER).toStageDp(density) }) else null,
            loupeAlignmentProvider = if (loupeProvider != null) ({ parseBoxAlignment(loupeProvider().align ?: "centerEnd") }) else null,
            lensBackgroundColorProvider = lensBgProvider,
            targetMotion = targetMotion,
            onLens = onLens,
            content = content,
        )
        return
    }
    val resting = style.glassOptics()
    fun opticsFor(l: LoupePayload) = resting.copy(
        thickness = l.thickness?.toFloat() ?: resting.thickness,
        ior = l.ior?.toFloat() ?: resting.ior,
        dispersion = l.dispersion?.toFloat() ?: resting.dispersion,
        lift = (l.lift ?: 0.0).toFloat(),
    )
    val staticOptics = opticsFor(loupe)
    val staticAnchor = loupe.anchor?.let { Offset(it.x.toFloat(), it.y.toFloat()) }
    // Lift drives size and zoom unless the author pinned them. The document model owns the glass
    // defaults so change builds can hand over between lift-driven and explicit values smoothly.
    val staticLensWidth = loupe.resolvedSize.toStageDp(density)
    val staticShape = if (loupe.shape == LoupeShapes.ROUNDED_RECT) GlassLoupeShape.RoundedRect else GlassLoupeShape.Circle
    val staticAspectRatio = loupe.aspectRatio?.toFloat() ?: style.glassAspectRatio
    val staticCornerRadius = (loupe.cornerRadius ?: LoupeGlass.DEFAULT_CORNER_RADIUS).toStageDp(density)
    val staticMaxZoom = loupe.resolvedMaxZoom.toFloat()
    GlassLoupeStage(
        targetKey = loupe.target,
        progress = progress,
        modifier = modifier,
        anchorInStage = {
            val l = loupeProvider?.invoke()
            if (l != null) l.anchor?.let { Offset(it.x.toFloat(), it.y.toFloat()) } else staticAnchor
        },
        anchorShare = { (loupeProvider?.invoke() ?: loupe).anchorShare.toFloat() },
        lensWidth = {
            val l = loupeProvider?.invoke()
            l?.resolvedSize?.toStageDp(density) ?: staticLensWidth
        },
        shape = staticShape,
        aspectRatio = staticAspectRatio,
        cornerRadius = staticCornerRadius,
        zoom = { (loupeProvider?.invoke() ?: loupe).resolvedZoom.toFloat() },
        maxZoom = staticMaxZoom,
        bitmapSampling = if (loupe.bitmapSampling == LoupeBitmapSampling.NEAREST) {
            GlassLoupeBitmapSampling.Nearest
        } else {
            GlassLoupeBitmapSampling.Smooth
        },
        lensBackgroundColor = lensBg,
        optics = {
            val l = loupeProvider?.invoke()
            if (l != null) opticsFor(l) else staticOptics
        },
        emergence = emergence,
        shapeProvider = if (loupeProvider != null) {
            {
                val s = loupeProvider().shape
                if (s == LoupeShapes.ROUNDED_RECT) GlassLoupeShape.RoundedRect else GlassLoupeShape.Circle
            }
        } else {
            null
        },
        aspectRatioProvider = if (loupeProvider != null) ({ loupeProvider().aspectRatio?.toFloat() ?: style.glassAspectRatio }) else null,
        cornerRadiusProvider = if (loupeProvider != null) ({ (loupeProvider().cornerRadius ?: LoupeGlass.DEFAULT_CORNER_RADIUS).toStageDp(density) }) else null,
        maxZoomProvider = if (loupeProvider != null) ({ loupeProvider().resolvedMaxZoom.toFloat() }) else null,
        lensBackgroundColorProvider = lensBgProvider,
        targetMotion = targetMotion,
        onLens = onLens,
        content = content,
    )
}
