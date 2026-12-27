package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Offset
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.explicitPosition
import kotlin.math.roundToInt

/**
 * How far a `change` build with a motion [path] has moved its node at eased [progress], in stage units,
 * from the place of [from].
 *
 * The stack puts a node on whole stage pixels, but the path joins the exact numbers of the two frames. From
 * x = 100.4 to x = 140.6 the path is 40.2 long and the node is drawn at 100 and then at 141, so it would
 * jump by 0.8 as it stops. The difference, always less than a pixel, is spread over the move instead.
 * A row or column ignores the position in the frame, so its children ([placedByFrame] is false) need no such change.
 */
internal fun changePathOffset(path: String, progress: Float, from: NodeSpec, to: NodeSpec, placedByFrame: Boolean): Offset {
    val along = sampleSvgPathOffset(path, progress)
    if (!placedByFrame) return along
    val start = from.frame.explicitPosition ?: return along
    val end = to.frame.explicitPosition ?: return along
    val p = progress.coerceIn(0f, 1f)
    fun rounding(a: Double, b: Double): Float = ((b.roundToInt() - b) - (a.roundToInt() - a)).toFloat() * p
    return Offset(along.x + rounding(start.x, end.x), along.y + rounding(start.y, end.y))
}
