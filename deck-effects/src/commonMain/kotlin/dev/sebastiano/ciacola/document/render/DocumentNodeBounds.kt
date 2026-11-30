package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.NodeSpec

/**
 * A node's bounds for size-dependent effects before layout: its frame, with the stage's size for an
 * auto-sized dimension (a conservative fallback that keeps, for example, 3D cameras clear).
 */
internal fun estimateNodeBounds(node: NodeSpec, stageSize: Size): Rect {
    val f = node.frame
    val x = (f?.x ?: 0.0).toFloat()
    val y = (f?.y ?: 0.0).toFloat()
    val w = (f?.w ?: stageSize.width.toDouble()).toFloat().coerceAtLeast(1f)
    val h = (f?.h ?: stageSize.height.toDouble()).toFloat().coerceAtLeast(1f)
    return Rect(x, y, x + w, y + h)
}
