package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange

/**
 * Geometry for the in-place text editor. Every function reads the text layout that the slide's
 * renderer really draws, so the caret, the selection and the pointer hits match the glyphs on the
 * stage at any zoom and on turned nodes.
 */
internal object InPlaceTextGeometry {
    /** How far outside the text a press still places the caret, in the text's own units. */
    const val HIT_SLACK = 8f

    /**
     * The text offset under [point] (in the editor's own space), or `null` when the point is
     * outside the laid-out text by more than [slack]. [toLocal] maps the point into the text's
     * own space, through the stage zoom and the node's draw transform.
     */
    fun offsetAt(layout: TextLayoutResult, point: Offset, toLocal: (Offset) -> Offset?, slack: Float = HIT_SLACK): Int? {
        val local = toLocal(point) ?: return null
        val box = Rect(0f, 0f, layout.size.width.toFloat(), layout.size.height.toFloat()).inflate(slack)
        if (!box.contains(local)) return null
        return layout.getOffsetForPosition(local).coerceIn(0, layout.layoutInput.text.length)
    }

    /**
     * The offset one visual line above ([lines] `< 0`) or below ([lines] `> 0`) [offset], at the
     * same horizontal position, by the rendered line breaks. Past the first line it is `0`, and
     * past the last line it is the text length, as in a native text field.
     */
    fun verticalMove(layout: TextLayoutResult, offset: Int, lines: Int): Int {
        val length = layout.layoutInput.text.length
        val clamped = offset.coerceIn(0, length)
        val line = layout.getLineForOffset(clamped)
        val target = line + lines
        if (target < 0) return 0
        if (target >= layout.lineCount) return length
        val x = layout.getHorizontalPosition(clamped, usePrimaryDirection = true)
        val y = (layout.getLineTop(target) + layout.getLineBottom(target)) / 2f
        return layout.getOffsetForPosition(Offset(x, y)).coerceIn(0, length)
    }

    /** The word around [offset], by the rendered layout's word boundaries. */
    fun wordAt(layout: TextLayoutResult, offset: Int): TextRange {
        val length = layout.layoutInput.text.length
        if (length == 0) return TextRange.Zero
        return layout.getWordBoundary(offset.coerceIn(0, length))
    }

    /**
     * The affine matrix that maps the text's own space into the editor's space, found from where
     * three points land. `null` when the mapping is not available (the text is detached).
     */
    fun affineFrom(toTarget: (Offset) -> Offset?): Matrix? {
        val origin = toTarget(Offset.Zero) ?: return null
        val unitX = toTarget(Offset(1f, 0f)) ?: return null
        val unitY = toTarget(Offset(0f, 1f)) ?: return null
        return Matrix().apply {
            values[Matrix.ScaleX] = unitX.x - origin.x
            values[Matrix.SkewY] = unitX.y - origin.y
            values[Matrix.SkewX] = unitY.x - origin.x
            values[Matrix.ScaleY] = unitY.y - origin.y
            values[Matrix.TranslateX] = origin.x
            values[Matrix.TranslateY] = origin.y
        }
    }

    /** The axis-aligned bounds of the text's box mapped through [matrix]. */
    fun mappedBounds(layout: TextLayoutResult, matrix: Matrix): Rect {
        val w = layout.size.width.toFloat()
        val h = layout.size.height.toFloat()
        val corners = listOf(Offset.Zero, Offset(w, 0f), Offset(w, h), Offset(0f, h)).map(matrix::map)
        return Rect(corners.minOf { it.x }, corners.minOf { it.y }, corners.maxOf { it.x }, corners.maxOf { it.y })
    }
}
