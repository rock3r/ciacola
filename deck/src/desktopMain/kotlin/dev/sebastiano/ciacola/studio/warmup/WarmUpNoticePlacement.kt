package dev.sebastiano.ciacola.studio.warmup

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import java.awt.Cursor
import kotlin.math.roundToInt
import org.jetbrains.jewel.foundation.Stroke
import org.jetbrains.jewel.foundation.modifier.border
import org.jetbrains.jewel.ui.component.styling.PopupContainerStyle

/**
 * Space between the warm-up notice and the edges of the area it floats over. Jewel has no token for
 * the margin of a floating panel, so this keeps the margin the notice always had.
 */
internal val WARM_UP_NOTICE_MARGIN: Dp = 12.dp

/**
 * Where the warm-up notice sits over the stage, as fractions of the free space around it: [x] is the
 * share of the free width to its left, [y] the share of the free height above it. `(0, 0)` is the
 * top-left corner and `(1, 1)`, the default, is the bottom-right corner. Fractions keep the notice in
 * the same relative place when the window changes size, and always inside it.
 */
@Immutable
data class WarmUpNoticePosition(val x: Float, val y: Float) {

    /** This position with each fraction in `0..1`. A value that is not finite becomes the default. */
    fun clamped(): WarmUpNoticePosition = WarmUpNoticePosition(x.toFraction(Default.x), y.toFraction(Default.y))

    companion object {
        /** The bottom-right corner, where the notice first appears. */
        val Default: WarmUpNoticePosition = WarmUpNoticePosition(1f, 1f)

        private fun Float.toFraction(fallback: Float): Float = if (isFinite()) coerceIn(0f, 1f) else fallback
    }
}

/** Turns a [WarmUpNoticePosition] into pixels inside an area, and back. */
internal object WarmUpNoticePlacement {

    /** The top-left corner of a [notice] at [position] inside an area of size [area], [marginPx] from its edges. */
    fun offsetOf(position: WarmUpNoticePosition, area: IntSize, notice: IntSize, marginPx: Int): IntOffset {
        val clamped = position.clamped()
        return IntOffset(
            x = marginPx + (freeSpace(area.width, notice.width, marginPx) * clamped.x).roundToInt(),
            y = marginPx + (freeSpace(area.height, notice.height, marginPx) * clamped.y).roundToInt(),
        )
    }

    /**
     * The position of a notice whose top-left corner the user moved to [topLeft]. A corner outside the
     * area is clamped, so the notice stays fully inside it. On an axis with no free space the notice
     * cannot move, and [fallback] keeps its fraction.
     */
    fun positionAt(
        topLeft: Offset,
        area: IntSize,
        notice: IntSize,
        marginPx: Int,
        fallback: WarmUpNoticePosition = WarmUpNoticePosition.Default,
    ): WarmUpNoticePosition {
        val freeX = freeSpace(area.width, notice.width, marginPx)
        val freeY = freeSpace(area.height, notice.height, marginPx)
        return WarmUpNoticePosition(
            x = if (freeX == 0) fallback.x else (topLeft.x - marginPx) / freeX,
            y = if (freeY == 0) fallback.y else (topLeft.y - marginPx) / freeY,
        ).clamped()
    }

    private fun freeSpace(area: Int, notice: Int, marginPx: Int): Int = (area - notice - 2 * marginPx).coerceAtLeast(0)
}

/**
 * The frame of the warm-up notice, drawn the way Jewel draws a [PopupContainerStyle] in the window:
 * the same corner size, drop shadow, inside border, background and content padding. The notice stays
 * in the Studio window and is not a Jewel `PopupContainer`, because a popup would be its own native
 * window, and the warm-up must draw in the Studio window (see [PresentationWarmUpPreview]).
 */
internal fun Modifier.warmUpNoticeFrame(style: PopupContainerStyle): Modifier {
    val metrics = style.metrics
    val colors = style.colors
    val shape = RoundedCornerShape(metrics.cornerSize)
    return this
        .dropShadow(
            shape,
            Shadow(radius = metrics.shadowSize, color = colors.shadow, offset = DpOffset(0.dp, metrics.shadowSize / 2)),
        )
        .border(Stroke.Alignment.Inside, metrics.borderWidth, colors.border, shape)
        .background(colors.background, shape)
        .clip(shape)
        .padding(metrics.contentPadding)
}

/** The sizes the last layout of [PresentationWarmUpNoticeLayer] measured, for the drag handle. */
private class WarmUpNoticeGeometry {
    var area: IntSize = IntSize.Zero
    var notice: IntSize = IntSize.Zero
    var marginPx: Int = 0

    fun offsetOf(position: WarmUpNoticePosition): IntOffset =
        WarmUpNoticePlacement.offsetOf(position, area, notice, marginPx)

    fun positionAt(topLeft: Offset, fallback: WarmUpNoticePosition): WarmUpNoticePosition =
        WarmUpNoticePlacement.positionAt(topLeft, area, notice, marginPx, fallback)
}

/**
 * Lays out the [PresentationWarmUpNotice] over the area this layer fills, at [position], and lets the
 * user move it by its title. A drag reports each new position to [onPositionChange] and the last one
 * to [onPositionCommit]; a double-click on the title commits [WarmUpNoticePosition.Default].
 *
 * The layer has no pointer input of its own, so clicks outside the notice reach the stage under it.
 * The title takes no focus, so a drag never moves focus away from the stage. [position] is read only
 * when the notice is placed: moving it never recomposes the notice, and never touches the warm-up.
 */
@Composable
fun PresentationWarmUpNoticeLayer(
    warmUp: PresentationWarmUp,
    position: () -> WarmUpNoticePosition,
    onPositionChange: (WarmUpNoticePosition) -> Unit,
    onPositionCommit: (WarmUpNoticePosition) -> Unit,
    onPresentNow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val geometry = remember { WarmUpNoticeGeometry() }
    val latestPosition by rememberUpdatedState(position)
    val latestChange by rememberUpdatedState(onPositionChange)
    val latestCommit by rememberUpdatedState(onPositionCommit)
    val dragHandle = remember(geometry) {
        Modifier
            .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR)))
            .pointerInput(geometry) {
                detectTapGestures(onDoubleTap = { latestCommit(WarmUpNoticePosition.Default) })
            }
            .pointerInput(geometry) {
                var topLeft = Offset.Zero
                detectDragGestures(
                    onDragStart = {
                        val start = geometry.offsetOf(latestPosition())
                        topLeft = Offset(start.x.toFloat(), start.y.toFloat())
                    },
                    onDragEnd = { latestCommit(latestPosition()) },
                    onDragCancel = { latestCommit(latestPosition()) },
                ) { change, dragAmount ->
                    change.consume()
                    topLeft += dragAmount
                    latestChange(geometry.positionAt(topLeft, latestPosition()))
                }
            }
            .testTag("ciacola-warmup-drag-handle")
    }
    Layout(
        content = { PresentationWarmUpNotice(warmUp, onPresentNow = onPresentNow, dragHandle = dragHandle) },
        modifier = modifier,
    ) { measurables, constraints ->
        // Measure inside the margins, so a notice taller or wider than the area never spills past it.
        val marginPx = WARM_UP_NOTICE_MARGIN.roundToPx()
        val placeable = measurables.firstOrNull()?.measure(
            Constraints(
                maxWidth = (constraints.maxWidth - 2 * marginPx).coerceAtLeast(0),
                maxHeight = (constraints.maxHeight - 2 * marginPx).coerceAtLeast(0),
            ),
        )
        layout(constraints.maxWidth, constraints.maxHeight) {
            if (placeable == null) return@layout
            geometry.area = IntSize(constraints.maxWidth, constraints.maxHeight)
            geometry.notice = IntSize(placeable.width, placeable.height)
            geometry.marginPx = marginPx
            placeable.place(geometry.offsetOf(latestPosition()))
        }
    }
}
