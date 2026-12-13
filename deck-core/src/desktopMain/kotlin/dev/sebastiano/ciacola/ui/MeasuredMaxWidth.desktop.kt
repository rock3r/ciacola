package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout

/**
 * The max width that a node gets in the layout pass, as state that composition can read.
 *
 * It replaces `BoxWithConstraints` where only a few values in a composition depend on the width
 * (#236). The content composes in the normal pass instead of in a subcomposition during layout, and
 * it recomposes only when the width changes. The value comes one frame after the layout that
 * measured it, so code that reads it must handle [UNMEASURED] on the first frame.
 */
@Stable
class MeasuredMaxWidth {
    /** The incoming max width in pixels, or [UNMEASURED] before the first measure. */
    var px: Int by mutableIntStateOf(UNMEASURED)
        internal set

    /** Whether a layout pass has measured the node yet. */
    val isMeasured: Boolean get() = px != UNMEASURED

    companion object {
        /** [px] before the first measure. */
        const val UNMEASURED: Int = -1
    }
}

/**
 * Writes the incoming max width to [state] in the layout pass, then measures and places the content
 * as if this modifier was not there.
 */
fun Modifier.measureMaxWidth(state: MeasuredMaxWidth): Modifier = layout { measurable, constraints ->
    val width = constraints.maxWidth
    // Compare without a read, so this write does not schedule a second measure of this node.
    if (Snapshot.withoutReadObservation { state.px } != width) state.px = width
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}
