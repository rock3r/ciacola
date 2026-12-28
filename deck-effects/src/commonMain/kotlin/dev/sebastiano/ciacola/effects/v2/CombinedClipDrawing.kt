package dev.sebastiano.ciacola.effects.v2

import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipPath

/**
 * Draws the content inside every clip of [shapes], from the one at [index] on, for a node that also draws
 * [overflowPx] past its frame, and up to [reachPx] with its text ([LayerEffects.buildClipPath]).
 *
 * The clips are nested. One path for all of them would need a path operation for each frame, and those are
 * not reliable on circles that nearly touch, such as two irises around the same centre.
 */
internal fun ContentDrawScope.drawContentInside(
    shapes: List<EffectClip.Shaped>,
    overflowPx: Float,
    reachPx: Float,
    index: Int = 0,
) {
    if (index >= shapes.size) {
        drawContent()
        return
    }
    clipPath(LayerEffects.buildClipPath(size, shapes[index], overflowPx, reachPx)) {
        this@drawContentInside.drawContentInside(shapes, overflowPx, reachPx, index + 1)
    }
}
