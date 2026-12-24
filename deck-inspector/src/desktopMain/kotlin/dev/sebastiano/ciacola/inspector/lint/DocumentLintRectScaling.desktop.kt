package dev.sebastiano.ciacola.inspector.lint

/** This rect scaled by [node]'s `scale` about its normalized `origin` (default: the centre). */
internal fun androidx.compose.ui.geometry.Rect.scaledAboutOrigin(node: dev.sebastiano.ciacola.document.NodeSpec): androidx.compose.ui.geometry.Rect {
    val scale = node.scale ?: return this
    val sx = scale.scaleX.toFloat()
    val sy = scale.scaleY.toFloat()
    if (sx == 1f && sy == 1f) return this
    val px = left + width * (node.origin?.x?.toFloat() ?: 0.5f)
    val py = top + height * (node.origin?.y?.toFloat() ?: 0.5f)
    // A negative scale mirrors an axis, so sort the transformed edges to keep left <= right and top <= bottom.
    val x1 = px + (left - px) * sx
    val x2 = px + (right - px) * sx
    val y1 = py + (top - py) * sy
    val y2 = py + (bottom - py) * sy
    return androidx.compose.ui.geometry.Rect(minOf(x1, x2), minOf(y1, y2), maxOf(x1, x2), maxOf(y1, y2))
}

/** The box around this rect as the stage draws [node]: scaled, then turned, about its `origin`. */
internal fun androidx.compose.ui.geometry.Rect.drawnBounds(node: dev.sebastiano.ciacola.document.NodeSpec): androidx.compose.ui.geometry.Rect {
    val scaled = scaledAboutOrigin(node)
    if (node.rotation % 360.0 == 0.0) return scaled
    val px = left + width * (node.origin?.x?.toFloat() ?: 0.5f)
    val py = top + height * (node.origin?.y?.toFloat() ?: 0.5f)
    val radians = Math.toRadians(node.rotation)
    val cos = kotlin.math.cos(radians).toFloat()
    val sin = kotlin.math.sin(radians).toFloat()
    val corners = listOf(scaled.topLeft, scaled.topRight, scaled.bottomLeft, scaled.bottomRight)
    val xs = corners.map { px + (it.x - px) * cos - (it.y - py) * sin }
    val ys = corners.map { py + (it.x - px) * sin + (it.y - py) * cos }
    return androidx.compose.ui.geometry.Rect(xs.min(), ys.min(), xs.max(), ys.max())
}

/**
 * The box to compare with other text and with the size of the slide. Around text turned by an odd
 * angle, the drawn box is mostly empty, so only quarter turns count there.
 */
internal fun androidx.compose.ui.geometry.Rect.overlapBounds(node: dev.sebastiano.ciacola.document.NodeSpec): androidx.compose.ui.geometry.Rect =
    if (node.rotation % 90.0 == 0.0) drawnBounds(node) else scaledAboutOrigin(node)
