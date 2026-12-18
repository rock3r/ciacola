package dev.sebastiano.ciacola.studio.warmup

import dev.sebastiano.ciacola.ui.StudioPointerIcons
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.roundToIntRect
import androidx.compose.ui.unit.dp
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
 * Where the warm-up notice sits over the stage viewport, as fractions of the free space around it: [x] is the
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

    /**
     * The part of a layer of size [layer] that a notice [noticeHeight] pixels high may sit in, in layer
     * pixels: the [stage] viewport, where Studio shows the slide. The stage never includes the
     * inspector on its right, so the notice never covers Speaker Notes there. When the stage is too
     * short for the notice and its margins, the area reaches down to the bottom of the layer, over the
     * timeline under the stage, but still never to the right of the stage. With no [stage] (not laid
     * out yet), the area is the whole layer.
     */
    fun areaIn(layer: IntSize, stage: IntRect?, noticeHeight: Int, marginPx: Int): IntRect {
        val whole = IntRect(IntOffset.Zero, layer)
        val inside = stage?.intersect(whole)?.takeIf { it.width > 0 && it.height > 0 } ?: return whole
        val bottom = if (inside.height < noticeHeight + 2 * marginPx) whole.bottom else inside.bottom
        return IntRect(inside.left, inside.top, inside.right, bottom)
    }

    /**
     * The size the layer places a notice by: the largest size it had since it appeared ([previous]),
     * or its [measured] size if that is larger. Placing a notice that shrinks (from the full panel to
     * the "Presentation ready" row) by its earlier size keeps its top-left corner where it was, so
     * nothing jumps under the pointer. [max] is the most room the layer has now, so a window that
     * shrinks still keeps the notice inside it.
     */
    fun anchorSize(previous: IntSize, measured: IntSize, max: IntSize): IntSize = IntSize(
        width = maxOf(previous.width, measured.width).coerceAtMost(maxOf(max.width, measured.width)),
        height = maxOf(previous.height, measured.height).coerceAtMost(maxOf(max.height, measured.height)),
    )

    /**
     * Whether a stage viewport of [stage] (in dp) is too small for the full notice. The full panel is
     * about 280 dp square; on a smaller stage it would cover half the slide, and reach down over the
     * timeline transport and the Issues dock. There the notice is the small one instead: narrower,
     * with a small preview beside its title. With no stage (not laid out yet), the notice is full.
     */
    fun isCompact(stage: DpSize?): Boolean =
        stage != null && (stage.width < FULL_NOTICE_MIN_STAGE.width || stage.height < FULL_NOTICE_MIN_STAGE.height)

    /** The smallest stage viewport that shows the full notice: see [isCompact]. */
    val FULL_NOTICE_MIN_STAGE: DpSize = DpSize(560.dp, 400.dp)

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
    /** Where the notice may sit, in layer pixels. */
    var area: IntRect = IntRect.Zero

    /** The size the notice is placed by: see [WarmUpNoticePlacement.anchorSize]. */
    var notice: IntSize = IntSize.Zero
    var marginPx: Int = 0

    /** Whether the last layout placed the small notice ([WarmUpNoticePlacement.isCompact]). */
    var compact: Boolean = false

    /** Whether the last layout placed a paused notice, which has no preview. */
    var paused: Boolean = false

    /** The layer's top-left corner in the window, to read the stage bounds in layer pixels. */
    var originInWindow: Offset by mutableStateOf(Offset.Zero)

    fun offsetOf(position: WarmUpNoticePosition): IntOffset =
        area.topLeft + WarmUpNoticePlacement.offsetOf(position, area.size, notice, marginPx)

    fun positionAt(topLeft: Offset, fallback: WarmUpNoticePosition): WarmUpNoticePosition =
        WarmUpNoticePlacement.positionAt(
            topLeft - Offset(area.left.toFloat(), area.top.toFloat()),
            area.size,
            notice,
            marginPx,
            fallback,
        )
}

/**
 * Lays out the [PresentationWarmUpNotice] over the stage, at [position], and lets the user move it
 * by its title. [stageBoundsInWindow] gives the stage viewport in window pixels: the notice stays
 * inside it (see [WarmUpNoticePlacement.areaIn]), so it never covers the inspector and its Speaker
 * Notes. With no bounds, the notice may sit anywhere in the area this layer fills. A drag reports
 * each new position to [onPositionChange] and the last one to [onPositionCommit]; a double-click on
 * the title commits [WarmUpNoticePosition.Default].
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
    stageBoundsInWindow: () -> Rect? = { null },
    onClose: () -> Unit = { warmUp.controller.dismiss() },
    onFocusChanged: (Boolean) -> Unit = {},
) {
    val geometry = remember { WarmUpNoticeGeometry() }
    val latestStageBounds by rememberUpdatedState(stageBoundsInWindow)
    val density = LocalDensity.current
    // Changes only when the stage crosses the size limit, so a resize never recomposes the notice otherwise.
    val compact by remember(density) {
        derivedStateOf {
            val stage = latestStageBounds()?.size
            WarmUpNoticePlacement.isCompact(stage?.let { with(density) { DpSize(it.width.toDp(), it.height.toDp()) } })
        }
    }
    val latestPosition by rememberUpdatedState(position)
    val latestChange by rememberUpdatedState(onPositionChange)
    val latestCommit by rememberUpdatedState(onPositionCommit)
    val dragHandle = remember(geometry) {
        Modifier
            .pointerHoverIcon(StudioPointerIcons.Move)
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
        content = {
            PresentationWarmUpNotice(
                warmUp,
                onPresentNow = onPresentNow,
                modifier = Modifier.onFocusChanged { onFocusChanged(it.hasFocus) },
                dragHandle = dragHandle,
                compact = compact,
                onClose = onClose,
            )
        },
        modifier = modifier.onPlaced { geometry.originInWindow = it.positionInWindow() },
    ) { measurables, constraints ->
        val marginPx = WARM_UP_NOTICE_MARGIN.roundToPx()
        val layer = IntSize(constraints.maxWidth, constraints.maxHeight)
        // Read in the layout pass only: a stage resize or move places the notice again, never recomposes it.
        val stage = latestStageBounds()?.translate(-geometry.originInWindow)?.roundToIntRect()
        val widthArea = WarmUpNoticePlacement.areaIn(layer, stage, noticeHeight = 0, marginPx = marginPx)
        // Measure inside the margins, so a notice taller or wider than the area never spills past it.
        val max = IntSize(
            width = (widthArea.width - 2 * marginPx).coerceAtLeast(0),
            height = (layer.height - 2 * marginPx).coerceAtLeast(0),
        )
        val placeable = measurables.firstOrNull()?.measure(Constraints(maxWidth = max.width, maxHeight = max.height))
        val paused = warmUp.controller.userPaused
        if (compact != geometry.compact || paused != geometry.paused) {
            // The other layout, or the panel without its preview, has another size: place it by its
            // own size. In the default bottom-right place, Pause and Resume then stay under the pointer.
            geometry.compact = compact
            geometry.paused = paused
            geometry.notice = IntSize.Zero
        }
        layout(layer.width, layer.height) {
            if (placeable == null) {
                // Gone: the next notice is placed by its own size.
                geometry.notice = IntSize.Zero
                return@layout
            }
            val measured = IntSize(placeable.width, placeable.height)
            geometry.notice = WarmUpNoticePlacement.anchorSize(geometry.notice, measured, max)
            geometry.area = WarmUpNoticePlacement.areaIn(layer, stage, geometry.notice.height, marginPx)
            geometry.marginPx = marginPx
            val offset = geometry.offsetOf(latestPosition())
            // Whatever the area, the notice stays inside the layer's margins.
            placeable.place(
                x = offset.x.coerceAtMost(layer.width - marginPx - measured.width).coerceAtLeast(marginPx),
                y = offset.y.coerceAtMost(layer.height - marginPx - measured.height).coerceAtLeast(marginPx),
            )
        }
    }
}
