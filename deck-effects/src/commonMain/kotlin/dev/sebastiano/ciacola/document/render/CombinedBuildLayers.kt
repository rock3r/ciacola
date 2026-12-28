package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.layoutFrameHeight
import dev.sebastiano.ciacola.effects.v2.LayerState
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The state of a node that two builds move at the same time: [outer], from the `by: child` build of its
 * container, and [inner], from its own build. Both keep their part, so the node does not jump when one of
 * them starts or ends.
 *
 * [nodeSize] is the size of the node in px, with 0 for a side that is not known. Two builds that scale or
 * turn around different points need it.
 */
internal fun combineBuildLayers(outer: LayerState, inner: LayerState, nodeSize: Size): LayerState {
    if (outer.isIdentity) return inner
    if (inner.isIdentity) return outer
    // The pivot belongs to whichever state transforms around it.
    val usesInnerPivot = inner.scaleX != 1f || inner.scaleY != 1f || inner.rotationZ != 0f || inner.perspective != null
    val shift = if (usesInnerPivot) pivotShift(outer, inner, nodeSize) else Offset.Zero
    val outerPerspective = outer.perspective
    val outerDistortion = outer.distortion
    return LayerState(
        alpha = (outer.alpha * inner.alpha).coerceIn(0f, 1f),
        translationX = outer.translationX + inner.translationX + shift.x,
        translationY = outer.translationY + inner.translationY + shift.y,
        scaleX = outer.scaleX * inner.scaleX,
        scaleY = outer.scaleY * inner.scaleY,
        rotationZ = outer.rotationZ + inner.rotationZ,
        transformOrigin = if (usesInnerPivot) inner.transformOrigin else outer.transformOrigin,
        blurRadiusPx = outer.blurRadiusPx + inner.blurRadiusPx,
        colorMatrix = combineColorMatrices(outer.colorMatrix, inner.colorMatrix),
        clip = outer.clip and inner.clip,
        perspective = inner.perspective?.let { if (outerPerspective == null) it else it.copy(outer = outerPerspective) } ?: outerPerspective,
        distortion = inner.distortion?.let { if (outerDistortion == null) it else it.copy(outer = outerDistortion) } ?: outerDistortion,
        repeat = inner.repeat ?: outer.repeat,
    )
}

/** The size that the frame of the node gives, with 0 for a side that the layout decides. */
internal fun NodeSpec.authoredSize(): Size = Size((frame?.w ?: 0.0).toFloat(), (layoutFrameHeight ?: 0.0).toFloat())

/** How far the node moves when [outer] scales and turns it around the pivot of [inner] and not around its own. */
private fun pivotShift(outer: LayerState, inner: LayerState, nodeSize: Size): Offset {
    if (outer.transformOrigin == inner.transformOrigin) return Offset.Zero
    val dx = (outer.transformOrigin.pivotFractionX - inner.transformOrigin.pivotFractionX) * nodeSize.width
    val dy = (outer.transformOrigin.pivotFractionY - inner.transformOrigin.pivotFractionY) * nodeSize.height
    val angle = outer.rotationZ * PI / 180.0
    val cosZ = cos(angle).toFloat()
    val sinZ = sin(angle).toFloat()
    val scaledX = dx * outer.scaleX
    val scaledY = dy * outer.scaleY
    return Offset(dx - (scaledX * cosZ - scaledY * sinZ), dy - (scaledX * sinZ + scaledY * cosZ))
}

/** The 4×5 matrix that applies [inner] and then [outer]. */
private fun combineColorMatrices(outer: FloatArray?, inner: FloatArray?): FloatArray? {
    if (outer == null || inner == null) return inner ?: outer
    return FloatArray(20) { i ->
        val row = i / 5 * 5
        val column = i % 5
        var sum = if (column == 4) outer[row + 4] else 0f
        for (k in 0 until 4) sum += outer[row + k] * inner[k * 5 + column]
        sum
    }
}
