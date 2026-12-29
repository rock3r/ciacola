package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.forStyle
import dev.sebastiano.ciacola.document.layoutFrameHeight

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

/**
 * The font size in px that motion presets use as 1 em for a whole text [node] whose height is not
 * authored (a text box, or a frame without `h`), or 0 when the frame height gives the em.
 * [estimateNodeBounds] stands in the stage's height there, which is no measure of a line of text.
 */
internal fun wholeTextEmPx(node: NodeSpec, colorResolver: DocumentColorResolver, density: Float): Float {
    val text = node.text ?: return 0f
    return if (node.layoutFrameHeight == null) textEmPx(text, colorResolver, density) else 0f
}

/**
 * The font size of [text] in px as the text renderer resolves it: its own size, then its theme
 * role's, then the base theme's. Sizes in a document are already stage px. 0 when it is unknown.
 */
internal fun textEmPx(text: TextPayload, colorResolver: DocumentColorResolver, density: Float): Float {
    val authored = text.size ?: colorResolver.themeSpec?.typography?.forStyle(text.style)?.size
    if (authored != null) return authored.toFloat()
    val fontSize = colorResolver.baseTheme.typography.roleStyle(text.style).fontSize
    return if (fontSize.isSp) fontSize.value * density else 0f
}
