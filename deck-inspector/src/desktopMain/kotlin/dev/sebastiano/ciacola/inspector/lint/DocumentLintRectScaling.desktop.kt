package dev.sebastiano.ciacola.inspector.lint

/** This rect scaled by [node]'s `scale` about its normalized `origin` (default: the centre). */
internal fun androidx.compose.ui.geometry.Rect.scaledAboutOrigin(node: dev.sebastiano.ciacola.document.NodeSpec): androidx.compose.ui.geometry.Rect {
    val scale = node.scale ?: return this
    val sx = scale.scaleX.toFloat()
    val sy = scale.scaleY.toFloat()
    if (sx == 1f && sy == 1f) return this
    val px = left + width * (node.origin?.x?.toFloat() ?: 0.5f)
    val py = top + height * (node.origin?.y?.toFloat() ?: 0.5f)
    return androidx.compose.ui.geometry.Rect(px + (left - px) * sx, py + (top - py) * sy, px + (right - px) * sx, py + (bottom - py) * sy)
}
