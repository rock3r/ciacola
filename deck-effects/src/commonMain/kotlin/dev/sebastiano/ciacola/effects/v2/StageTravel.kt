package dev.sebastiano.ciacola.effects.v2

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.Affine2D

/**
 * How an element inside a scaled or turned container goes over the edge of the slide. The effect finds
 * its way on the slide, from [bounds], and [toLayer] gives the way that the element's layer must go.
 */
@Immutable
data class StageTravel(
    /** The box around the resting element, on the slide. */
    val bounds: Rect,
    /** From the slide to the element's layer. Only its turn and its scale count. */
    private val fromStage: Affine2D,
) {
    fun toLayer(way: Offset): Offset = Offset(
        x = (fromStage.a * way.x + fromStage.c * way.y).toFloat(),
        y = (fromStage.b * way.x + fromStage.d * way.y).toFloat(),
    )
}
