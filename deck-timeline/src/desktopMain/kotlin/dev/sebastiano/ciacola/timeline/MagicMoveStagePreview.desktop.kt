package dev.sebastiano.ciacola.timeline

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.vector.PathParser
import dev.sebastiano.ciacola.document.DeckDocument

/**
 * Where one travelling element starts and ends on the stage, in stage units, and its own path.
 *
 * [start] and [end] are the element's centres as the renderer lays them out: they come from the
 * matched pair's document transforms, so nested containers and flow layout are included. A raw
 * `frame` would place a nested or flowed element in the wrong spot.
 */
internal data class MagicMoveStagePreview(val start: Offset, val end: Offset, val pathData: String?)

internal fun magicMoveStagePreview(
    doc: DeckDocument,
    themeName: String?,
    ref: DocumentTimelineTrackRef.TransitionTrackBar,
): MagicMoveStagePreview? {
    val pair = MagicMovePathPresets.pair(doc, ref.fromSlideId, ref.toSlideId, ref.nodeId) ?: return null
    val fromFrame = pair.fromNode.frame
    val toFrame = pair.toNode.frame
    val s = pair.fromAffine.mapPoint((fromFrame?.w ?: 0.0) / 2, (fromFrame?.h ?: 0.0) / 2)
    val e = pair.toAffine.mapPoint((toFrame?.w ?: 0.0) / 2, (toFrame?.h ?: 0.0) / 2)
    val path = MagicMoveElementEdits.effectiveTransition(doc, themeName, ref.fromSlideId)
        ?.elements?.get(ref.nodeId)?.path?.takeIf { it.isNotBlank() }
    return MagicMoveStagePreview(Offset(s.x.toFloat(), s.y.toFloat()), Offset(e.x.toFloat(), e.y.toFloat()), path)
}

/**
 * The trajectory the renderer plays for [pathData], in canvas pixels: at progress `p` the element
 * sits at `start + (end - start)·p + path(p) - pathEnd·p`, sampled by arc length. This matches the
 * runtime even when the path's end does not reach the destination. Returns `null` when the path
 * cannot be parsed, so the caller draws a straight line, as the runtime moves straight.
 */
internal fun stagePathFrom(
    pathData: String,
    start: Offset,
    end: Offset,
    scaleX: Float,
    scaleY: Float,
    samples: Int = 64,
): Path? {
    val source = runCatching { PathParser().parsePathString(pathData).toPath() }.getOrNull() ?: return null
    val measure = PathMeasure().apply { setPath(source, false) }
    val length = measure.length
    if (!length.isFinite() || length <= 0f) return null
    val origin = measure.getPosition(0f)
    val pathEnd = measure.getPosition(length) - origin
    val chord = end - start
    return Path().apply {
        for (i in 0..samples) {
            val p = i.toFloat() / samples
            val at = measure.getPosition(length * p) - origin
            val x = start.x + chord.x * p + at.x - pathEnd.x * p
            val y = start.y + chord.y * p + at.y - pathEnd.y * p
            if (i == 0) moveTo(x * scaleX, y * scaleY) else lineTo(x * scaleX, y * scaleY)
        }
    }
}
