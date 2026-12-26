package dev.sebastiano.ciacola.presenter

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.constrain
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import kotlin.math.max
import kotlin.math.min

/*
 * The Presenter's `Current` and `Next` previews take their sizes from the room below the top bar.
 * These layouts work the sizes out in the layout pass, so the dashboard needs no
 * `BoxWithConstraints` and a window resize re-measures the previews without recomposing them (#236).
 */

/**
 * The preview sizes for the current room: [presenterPreviewSizes] writes them while it measures
 * the dashboard body, and the previews' own layouts read them later in the same pass.
 */
@Stable
internal class PresenterPreviewSizes {
    /** The arrangement and widths of the two previews. */
    var layout: PresenterPreviewLayout by mutableStateOf(PresenterPreviewLayout(false, 1.dp, 1.dp, 1.dp))
        private set

    /** Width of the preview column, padding included: it hugs its previews and leaves the rest to the notes. */
    var columnWidth: Dp by mutableStateOf(0.dp)
        private set

    /** Width divided by height of both previews: the shape of the deck's stage. */
    var aspectRatio: Float by mutableStateOf(16f / 9f)
        private set

    internal fun update(layout: PresenterPreviewLayout, columnWidth: Dp, aspectRatio: Float) {
        // Compare without a read, so these writes do not schedule another measure of the writer.
        Snapshot.withoutReadObservation {
            if (this.layout != layout) this.layout = layout
            if (this.columnWidth != columnWidth) this.columnWidth = columnWidth
            if (this.aspectRatio != aspectRatio) this.aspectRatio = aspectRatio
        }
    }
}

/**
 * Works out [sizes] from the incoming max size: the preview area is the share of the width that
 * [notesFraction] leaves, less [PresenterPreviewPadding] on each side. The layout pass reads
 * [aspectRatio], the shape of the deck's stage.
 */
internal fun Modifier.presenterPreviewSizes(
    sizes: PresenterPreviewSizes,
    notesFraction: Float,
    aspectRatio: () -> Float,
): Modifier =
    layout { measurable, constraints ->
        val ratio = aspectRatio()
        val previewArea = constraints.maxWidth.toDp() * (1f - notesFraction)
        val layout = presenterPreviewLayout(
            availableWidth = previewArea - PresenterPreviewPadding * 2,
            availableHeight = constraints.maxHeight.toDp() - PresenterPreviewPadding * 2,
            aspectRatio = ratio,
        )
        sizes.update(layout, min(previewArea, layout.contentWidth + PresenterPreviewPadding * 2), ratio)
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }

/** `Modifier.width`, with the width read in the layout pass. */
internal fun Modifier.widthFrom(width: () -> Dp): Modifier = sizeFrom(width, height = null)

/**
 * `Modifier.size` (or `Modifier.width` when [height] is null), with the size read in the layout
 * pass. Like those modifiers, it keeps the size inside the incoming constraints.
 */
internal fun Modifier.sizeFrom(width: () -> Dp, height: (() -> Dp)?): Modifier = layout { measurable, constraints ->
    val w = width().roundToPx().coerceAtLeast(0)
    val h = height?.invoke()?.roundToPx()?.coerceAtLeast(0)
    val target = if (h == null) {
        Constraints(minWidth = w, maxWidth = w)
    } else {
        Constraints(minWidth = w, maxWidth = w, minHeight = h, maxHeight = h)
    }
    val placeable = measurable.measure(constraints.constrain(target))
    layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
}

/**
 * A one-child `Box` whose alignment is read in the layout pass: centred on the start edge side by
 * side, so a short row never strands the column's lower half, and top-start when stacked.
 */
@Composable
internal fun PresenterPreviewAlignedBox(
    sideBySide: () -> Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val looseConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        val placeables = measurables.map { it.measure(looseConstraints) }
        val width = max(constraints.minWidth, placeables.maxOfOrNull { it.width } ?: 0)
        val height = max(constraints.minHeight, placeables.maxOfOrNull { it.height } ?: 0)
        val alignment = if (sideBySide()) Alignment.CenterStart else Alignment.TopStart
        layout(width, height) {
            for (placeable in placeables) {
                placeable.place(alignment.align(IntSize(placeable.width, placeable.height), IntSize(width, height), layoutDirection))
            }
        }
    }
}

/**
 * The previews side by side (a `Row`, top-aligned) or stacked (a `Column`, start-aligned), with
 * [PresenterPreviewGap] between them. The choice is read in the layout pass. It measures and places
 * its children as a `Row` or `Column` with `Arrangement.spacedBy` does, for children without weights.
 */
@Composable
internal fun PresenterPreviewArrangement(
    sideBySide: () -> Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val horizontal = sideBySide()
        val mainMin = if (horizontal) constraints.minWidth else constraints.minHeight
        val mainMax = if (horizontal) constraints.maxWidth else constraints.maxHeight
        val crossMin = if (horizontal) constraints.minHeight else constraints.minWidth
        val crossMax = if (horizontal) constraints.maxHeight else constraints.maxWidth
        val spacing = PresenterPreviewGap.roundToPx()

        var fixedSpace = 0
        var crossSpace = 0
        var spaceAfterLast = 0
        val placeables = arrayOfNulls<Placeable>(measurables.size)
        val mainSizes = IntArray(measurables.size)
        for ((index, measurable) in measurables.withIndex()) {
            val remaining = mainMax - fixedSpace
            val childMainMax = if (mainMax == Constraints.Infinity) Constraints.Infinity else remaining.coerceAtLeast(0)
            val placeable = measurable.measure(
                if (horizontal) {
                    Constraints(minWidth = 0, maxWidth = childMainMax, minHeight = 0, maxHeight = crossMax)
                } else {
                    Constraints(minWidth = 0, maxWidth = crossMax, minHeight = 0, maxHeight = childMainMax)
                },
            )
            val main = if (horizontal) placeable.width else placeable.height
            val cross = if (horizontal) placeable.height else placeable.width
            mainSizes[index] = main
            spaceAfterLast = min(spacing, (remaining - main).coerceAtLeast(0))
            fixedSpace += main + spaceAfterLast
            crossSpace = max(crossSpace, cross)
            placeables[index] = placeable
        }
        fixedSpace -= spaceAfterLast

        val mainSize = max(fixedSpace.coerceAtLeast(0), mainMin)
        val crossSize = max(crossSpace, crossMin)
        // Arrangement.spacedBy: each child after the previous one and the spacing, never past the end.
        val positions = IntArray(measurables.size)
        var occupied = 0
        for (index in mainSizes.indices) {
            positions[index] = min(occupied, mainSize - mainSizes[index])
            val lastSpace = min(spacing, mainSize - positions[index] - mainSizes[index])
            occupied = positions[index] + mainSizes[index] + lastSpace
        }
        layout(if (horizontal) mainSize else crossSize, if (horizontal) crossSize else mainSize) {
            placeables.forEachIndexed { index, placeable ->
                if (horizontal) placeable!!.place(positions[index], 0) else placeable!!.place(0, positions[index])
            }
        }
    }
}
