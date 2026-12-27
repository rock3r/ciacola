package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.SurfaceSpec
import kotlin.math.min

/**
 * The corner radius that this surface draws at [size], in pixels. While an animation changes the
 * radius, each end counts for at most half of the short side, as that is all it can draw. Otherwise a
 * pill with a radius of 999 would stay a pill until almost the end of the animation. Two pills stay a pill.
 */
internal fun SurfaceSpec.drawnCornerRadius(size: Size): Float {
    val radius = (cornerRadius ?: 0.0).coerceAtLeast(0.0)
    val from = cornerRadiusFrom
    val to = cornerRadiusTo
    if (from == to) return radius.toFloat()
    val limit = min(size.width, size.height) * 0.5
    if (from <= limit && to <= limit) return radius.toFloat()
    val share = ((radius - from) / (to - from)).coerceIn(0.0, 1.0)
    val drawnFrom = min(from, limit)
    return (drawnFrom + (min(to, limit) - drawnFrom) * share).toFloat()
}
