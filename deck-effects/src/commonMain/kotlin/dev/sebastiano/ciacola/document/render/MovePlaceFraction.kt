package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Density
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.explicitPosition
import dev.sebastiano.ciacola.document.layoutFrameHeight
import kotlin.math.roundToInt

/*
 * A layout puts an element on whole stage pixels, so a slow move goes in steps of one pixel. These functions
 * give the part that the layout leaves out, and the element's own layer adds it. The line goes from the whole
 * pixel where the element rests before the move to the one where it rests after it, so the part is 0 at both
 * ends.
 *
 * An axis on which the size also changes gets 0. The layout rounds the size as well, so the far edge would
 * shake against a place that is not rounded.
 */

/**
 * What to add to the whole pixel at which a stack puts [placed], a node on its way from [from] to [to] at
 * eased [progress]. A curve can take [progress] below 0 or above 1. The place of a node without a position
 * of its own is not known here, so it gets 0.
 */
internal fun changePlaceFraction(from: NodeSpec, to: NodeSpec, placed: NodeSpec, progress: Float): Offset {
    val start = from.frame.explicitPosition ?: return Offset.Zero
    val end = to.frame.explicitPosition ?: return Offset.Zero
    val now = placed.frame.explicitPosition ?: return Offset.Zero
    fun fraction(a: Double, b: Double, at: Double): Float =
        (between(a.roundToInt().toDouble(), b.roundToInt().toDouble(), progress) - at.roundToInt()).toFloat()
    return Offset(
        x = if (from.frame?.w == to.frame?.w) fraction(start.x, end.x, now.x) else 0f,
        y = if (from.layoutFrameHeight == to.layoutFrameHeight) fraction(start.y, end.y, now.y) else 0f,
    )
}

/**
 * What to add to the whole pixel at which a container that travels between two slides puts the child of
 * [entry]: the place from [resolveChildLookaheadBox] plus the container's padding. It is 0 for a child that
 * is on one slide only.
 */
internal fun travellingPlaceFraction(
    entry: TravellingChildEntry,
    fromSlideId: String,
    toSlideId: String,
    moveProgress: Float,
    fromPad: PaddingSpec,
    toPad: PaddingSpec,
    density: Density,
    lookaheadStore: CrossSlideLookaheadGeometryStore?,
): Offset {
    if (lookaheadStore == null || entry !is TravellingChildEntry.Matched) return Offset.Zero
    val from = lookaheadStore.get(fromSlideId, entry.fromNode.id) ?: return Offset.Zero
    val to = lookaheadStore.get(toSlideId, entry.toNode.id) ?: return Offset.Zero
    // As in the layout, a curve that overshoots moves the padding past its end, but not the child's own place.
    val p = moveProgress.coerceIn(0f, 1f)
    fun pixels(padding: Double): Int = with(density) { padding.toStageDp(density).roundToPx() }.coerceAtLeast(0)
    fun fraction(a: Double, b: Double, padA: Double, padB: Double): Float {
        val place = between(a, b, p)
        val padding = between(pixels(padA).toDouble(), pixels(padB).toDouble(), moveProgress)
        return (place - place.roundToInt() + padding - pixels(between(padA, padB, moveProgress))).toFloat()
    }
    return Offset(
        x = if (from.widthPx == to.widthPx) fraction(from.localX, to.localX, fromPad.left, toPad.left) else 0f,
        y = if (from.heightPx == to.heightPx) fraction(from.localY, to.localY, fromPad.top, toPad.top) else 0f,
    )
}

private fun between(a: Double, b: Double, progress: Float): Double = a + (b - a) * progress
