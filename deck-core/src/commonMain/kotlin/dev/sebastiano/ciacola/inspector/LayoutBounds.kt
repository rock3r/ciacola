package dev.sebastiano.ciacola.inspector

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates

/**
 * The unclipped box around [target] in this layout. Unlike [LayoutCoordinates.localBoundingBoxOf], it also
 * places an element without a height or a width, such as a flat line: Compose gives [Rect.Zero] for one.
 */
fun LayoutCoordinates.layoutBoundsOf(target: LayoutCoordinates): Rect {
    val size = target.size
    if (size.width > 0 && size.height > 0) return localBoundingBoxOf(target, clipBounds = false)
    val a = localPositionOf(target, Offset.Zero)
    val b = localPositionOf(target, Offset(size.width.toFloat(), size.height.toFloat()))
    return Rect(minOf(a.x, b.x), minOf(a.y, b.y), maxOf(a.x, b.x), maxOf(a.y, b.y))
}
