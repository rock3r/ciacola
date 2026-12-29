package dev.sebastiano.ciacola.effects

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import dev.sebastiano.ciacola.inspector.StageRootCoordinatesHolder

/**
 * The slide background as the stage draws it, for the glass lenses above it.
 *
 * [recordGlassLensBackdrop] records the background once, and a lens draws the same recording again
 * under its zoom. So the lens needs no second brush or decoded image, and gradients and images are
 * rendered at the zoomed size.
 */
@Stable
internal class GlassLensBackdrop(
    val layer: GraphicsLayer,
    /** One colour all over at every moment, as while one solid background fades into another. */
    val isSolid: Boolean = false,
) {
    var coordinates: LayoutCoordinates? by mutableStateOf(null)
}

/**
 * What a [GlassLoupeStage] shows behind its content. `null` when the background is one solid colour
 * that does not change: the lens then fills itself with [effectiveBackgroundColor]. A
 * [MagnifierLoupeStage] uses it only when it is [GlassLensBackdrop.isSolid].
 */
internal val LocalGlassLensBackdrop = compositionLocalOf<GlassLensBackdrop?> { null }

/**
 * The place of the slide that holds the content, inside the layer that a slide transition moves. A point of the
 * slide, such as the anchor of a glass lens, goes through this one: the stage does not move with the slide.
 * `null` outside a slide.
 */
internal val LocalSlideRootCoordinates = compositionLocalOf<StageRootCoordinatesHolder?> { null }

@Composable
internal fun rememberGlassLensBackdrop(isSolid: Boolean = false): GlassLensBackdrop {
    val layer = rememberGraphicsLayer()
    return remember(layer, isSolid) { GlassLensBackdrop(layer, isSolid) }
}

/** Draws the content as usual and records it in [backdrop], when there is one. */
internal fun Modifier.recordGlassLensBackdrop(backdrop: GlassLensBackdrop?): Modifier =
    if (backdrop == null) {
        this
    } else {
        onPlaced { backdrop.coordinates = it }.drawWithContent {
            backdrop.layer.record { this@drawWithContent.drawContent() }
            drawLayer(backdrop.layer)
        }
    }

/**
 * Draws [backdrop] where the stage shows it, in the coordinates of [local]: the loupe can be smaller
 * than the slide, or sit in a moved, scaled or rotated container. [matrix] is reused between frames.
 */
internal fun DrawScope.drawGlassLensBackdrop(backdrop: GlassLensBackdrop, local: LayoutCoordinates?, matrix: Matrix) {
    val source = backdrop.coordinates?.takeIf { it.isAttached } ?: return
    if (local == null || !local.isAttached) return
    local.transformFrom(source, matrix)
    withTransform({ transform(matrix) }) { drawLayer(backdrop.layer) }
}
