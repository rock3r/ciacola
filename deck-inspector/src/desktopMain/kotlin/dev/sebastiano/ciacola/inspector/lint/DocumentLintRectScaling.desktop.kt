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
