package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.unit.Dp

/**
 * A node's width, predicted from its window's content width, for a composition that depends on a
 * width class (#236). It replaces `BoxWithConstraints` where the content changes only when a
 * breakpoint is crossed.
 *
 * The node's width is the window's content width less an inset that [measureWindowInset] measures
 * in the layout pass. A window resize changes both widths in the same frame, so while the inset
 * holds the prediction is right in that frame. When the inset changes (a panel beside the node
 * opens or closes), the prediction is right one frame later.
 *
 * Until the first measure the inset is [initialInsetPx]. [UNMEASURED] means it is not known. A
 * caller that rebuilds the node often (a panel that opens and closes) can keep the instance outside
 * the node, so that the first frame of a new node uses the last measured inset.
 */
@Stable
class WindowRelativeWidth(initialInsetPx: Int = UNMEASURED) {
    /** The window's content width less the node's incoming max width, in pixels, or [UNMEASURED]. */
    var insetPx: Int by mutableIntStateOf(initialInsetPx)
        private set

    /** Whether the inset is known, so [widthPx] can be read. */
    val isMeasured: Boolean get() = insetPx != UNMEASURED

    /** The node's predicted width in pixels. Read it only when [isMeasured]. */
    fun widthPx(windowInfo: WindowInfo): Int = windowInfo.containerSize.width - insetPx

    internal fun update(insetPx: Int) {
        // Compare without a read, so this write does not schedule a second measure of the node.
        if (Snapshot.withoutReadObservation { this.insetPx } != insetPx) this.insetPx = insetPx
    }

    companion object {
        /** [insetPx] when no layout pass has measured the node yet and no guess was given. */
        const val UNMEASURED: Int = Int.MIN_VALUE
    }
}

/**
 * Measures [width]'s inset from [windowInfo]'s content width in the layout pass, then measures and
 * places the content as if this modifier was not there.
 */
fun Modifier.measureWindowInset(width: WindowRelativeWidth, windowInfo: WindowInfo): Modifier =
    layout { measurable, constraints ->
        width.update(windowInfo.containerSize.width - constraints.maxWidth)
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }

/**
 * The class that [classify] gives the predicted width of [width], or [unmeasured] before the inset
 * is known. A composition that reads it recomposes only when the class changes, not on every pixel
 * of a resize.
 */
@Composable
fun <T> rememberWindowWidthClass(width: WindowRelativeWidth, unmeasured: T, classify: (Dp) -> T): State<T> {
    val windowInfo = LocalWindowInfo.current
    val density = LocalDensity.current
    val latestClassify = rememberUpdatedState(classify)
    val latestUnmeasured = rememberUpdatedState(unmeasured)
    return remember(windowInfo, density, width) {
        derivedStateOf {
            if (width.isMeasured) {
                latestClassify.value(with(density) { width.widthPx(windowInfo).toDp() })
            } else {
                latestUnmeasured.value
            }
        }
    }
}
