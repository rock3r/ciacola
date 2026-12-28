package dev.sebastiano.ciacola.inspector.element

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import dev.sebastiano.ciacola.document.Affine2D
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.inspector.document.snapHalfUnit
import java.awt.Cursor
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt

/**
 * The frame of a turned node as it draws: its local box mapped to the stage. [origin] is where the
 * box's top-left corner lands, and [ux] and [uy] are its top and left edges as vectors. As in
 * Keynote, the selection outline and the handles of a turned node follow this frame, not the
 * axis-aligned box around it. [axisX] and [axisY] are the unit vectors along the box's local axes. A flat line
 * has an edge without a length, so they are given apart from the edges.
 */
@Immutable
internal data class StageQuad(
    val origin: Offset,
    val ux: Offset,
    val uy: Offset,
    val axisX: Offset = ux.unitOr(Offset(1f, 0f)),
    val axisY: Offset = uy.unitOr(Offset(0f, 1f)),
) {
    val width: Float get() = ux.getDistance()
    val height: Float get() = uy.getDistance()
    val center: Offset get() = origin + ux / 2f + uy / 2f

    /** The angle of the top edge in degrees. The y axis points down, so clockwise is positive. */
    val angleDegrees: Double get() = atan2(axisX.y.toDouble(), axisX.x.toDouble()) * 180.0 / PI

    /** The point at the normalised local position ([nx], [ny]): (0, 0) is the top-left corner. */
    fun pointAt(nx: Float, ny: Float): Offset = origin + ux * nx + uy * ny

    /** The corners in drawing order: top-left, top-right, bottom-right, bottom-left. */
    val corners: List<Offset> get() = listOf(pointAt(0f, 0f), pointAt(1f, 0f), pointAt(1f, 1f), pointAt(0f, 1f))

    /** The axis-aligned box around the frame. */
    val bounds: Rect
        get() {
            val c = corners
            return Rect(c.minOf { it.x }, c.minOf { it.y }, c.maxOf { it.x }, c.maxOf { it.y })
        }

    /** The same frame with every length multiplied by [scale] (stage units to overlay px). */
    fun scaled(scale: Float): StageQuad = copy(origin = origin * scale, ux = ux * scale, uy = uy * scale)

    fun translate(dx: Float, dy: Float): StageQuad = copy(origin = origin + Offset(dx, dy))

    /** This box with both sides at least [least] long. A shorter side grows by the same amount at both ends. */
    fun atLeast(least: Float): StageQuad {
        if (width >= least && height >= least) return this
        val w = width.coerceAtLeast(least)
        val h = height.coerceAtLeast(least)
        val start = origin - axisX * ((w - width) / 2f) - axisY * ((h - height) / 2f)
        return copy(origin = start, ux = axisX * w, uy = axisY * h)
    }

    /**
     * Whether [point] is inside the frame, or within [marginStage] of it along its own axes (its
     * edges count as inside). The margin keeps a thin turned line easy to hit.
     */
    fun contains(point: Offset, marginStage: Float = 0f): Boolean {
        val w = width
        val h = height
        if (w <= 0f && h <= 0f) return false
        val d = point - origin
        val u = d.dot(axisX)
        val v = d.dot(axisY)
        val slack = marginStage + 1e-3f
        return u >= -slack && u <= w + slack && v >= -slack && v <= h + slack
    }
}

internal fun Offset.dot(other: Offset): Float = x * other.x + y * other.y

internal fun Rect.toFrameSpec(): FrameSpec =
    FrameSpec(x = left.toDouble(), y = top.toDouble(), w = width.toDouble(), h = height.toDouble())

private fun Offset.unitOr(fallback: Offset): Offset {
    val length = getDistance()
    return if (length > 1e-6f) this / length else fallback
}

/**
 * The turned frame of a `width × height` box drawn through [m], or `null` when the box draws
 * without a turn. A box that is only scaled or flipped keeps the axis-aligned frame, and so does a
 * sheared box (a turned child of a non-uniformly scaled parent), whose frame is no rectangle.
 */
internal fun turnedStageQuadOf(m: Affine2D, width: Float, height: Float): StageQuad? {
    if (width <= 0f && height <= 0f) return null
    val o = m.mapPoint(0.0, 0.0)
    val origin = Offset(o.x.toFloat(), o.y.toFloat())
    val x = Offset(m.a.toFloat(), m.b.toFloat())
    val y = Offset(m.c.toFloat(), m.d.toFloat())
    val lx = x.getDistance()
    val ly = y.getDistance()
    if (lx < 1e-6f || ly < 1e-6f) return null
    // A turn shows as a coupled axis, or as both axes reversed (a half turn).
    val turned = abs(m.b) > 1e-6 * abs(m.a).coerceAtLeast(1e-6) || abs(m.c) > 1e-6 * abs(m.d).coerceAtLeast(1e-6) ||
        (m.a < 0.0 && m.d < 0.0)
    if (!turned) return null
    if (abs(x.dot(y)) > 1e-3f * lx * ly) return null
    return StageQuad(origin, ux = x * width, uy = y * height, axisX = x / lx, axisY = y / ly)
}

/** -1, 0 or 1: the side of the frame [this] handle sits on along the local x axis. */
internal val StageResizeHandle.localDirX: Int
    get() = when (normX) {
        0f -> -1
        1f -> 1
        else -> 0
    }

/** -1, 0 or 1: the side of the frame [this] handle sits on along the local y axis. */
internal val StageResizeHandle.localDirY: Int
    get() = when (normY) {
        0f -> -1
        1f -> 1
        else -> 0
    }

/**
 * Center of [handle] on a turned frame, in the frame's space: pushed [outsetPx] + half a handle
 * outside the frame along the local axes, as [stageHandleCenter] does on an axis-aligned box.
 */
internal fun stageHandleCenter(handle: StageResizeHandle, quad: StageQuad, outsetPx: Float, handlePx: Float): Offset {
    val push = outsetPx + handlePx / 2f
    return quad.pointAt(handle.normX, handle.normY) +
        quad.axisX * (handle.localDirX * push) +
        quad.axisY * (handle.localDirY * push)
}

/** The outward direction of [handle] on [quad], on screen. */
internal fun stageHandleDirection(handle: StageResizeHandle, quad: StageQuad): Offset =
    quad.axisX * handle.localDirX.toFloat() + quad.axisY * handle.localDirY.toFloat()

private val RESIZE_CURSORS_CLOCKWISE_FROM_EAST = intArrayOf(
    Cursor.E_RESIZE_CURSOR,
    Cursor.SE_RESIZE_CURSOR,
    Cursor.S_RESIZE_CURSOR,
    Cursor.SW_RESIZE_CURSOR,
    Cursor.W_RESIZE_CURSOR,
    Cursor.NW_RESIZE_CURSOR,
    Cursor.N_RESIZE_CURSOR,
    Cursor.NE_RESIZE_CURSOR,
)

/**
 * The resize cursor closest to [direction] (on screen, y down), so a turned handle shows the arrow
 * that points the way it drags. AWT has eight resize cursors, one per 45°.
 */
internal fun resizeCursorFor(direction: Offset): Int {
    if (direction.getDistance() < 1e-6f) return Cursor.MOVE_CURSOR
    val degrees = atan2(direction.y.toDouble(), direction.x.toDouble()) * 180.0 / PI
    val sector = ((degrees / 45.0).roundToInt() % 8 + 8) % 8
    return RESIZE_CURSORS_CLOCKWISE_FROM_EAST[sector]
}

/**
 * A single selected node that draws turned: its turned [quad] and authored [layout] (stage units),
 * and [forward], which gives the turned frame the node would draw at for another layout rect. The
 * handles sit on [quad], and a handle drag resizes [layout] along the node's own axes.
 */
internal class StageTurnedFrame(
    val quad: StageQuad,
    val layout: Rect,
    val forward: (Rect) -> StageQuad?,
)

/**
 * Resizes a turned node from one of its handles along its own axes, as Keynote does: the pointer
 * delta [deltaStage] (stage units, on screen) is turned into the node's local axes, the local frame
 * is resized with [computeResizedFrame] (so `⌥`, Shift, the minimum size, the text floor and text boxes
 * behave as on a level node), and the frame is then placed so that the opposite handle (the centre
 * with [symmetric]) stays where it was on the stage.
 *
 * [startLayout] is the authored frame in stage units and [forward] maps a layout rect to the
 * turned frame it draws at. Returns the new authored frame in stage units, or `null` when the
 * map cannot be inverted. With [widthOnly], the result has no height, like [computeResizedFrame].
 * The node then draws as tall as its text at the new width, which [heightForWidth] gives. The node
 * turns about the centre of that height, so the position depends on it. The top edge stays on its
 * line, and the text adds or removes lines at the bottom.
 * [snap] rounds the size (see [ContainerSpace.snap]).
 */
internal fun computeTurnedResizedFrame(
    handle: StageResizeHandle,
    startLayout: Rect,
    forward: (Rect) -> StageQuad?,
    deltaStage: Offset,
    minHeightForWidth: ((Double) -> Double)? = null,
    heightForWidth: ((Double) -> Double)? = null,
    symmetric: Boolean = false,
    widthOnly: Boolean = false,
    proportions: ProportionalSides? = null,
    snap: (Double) -> Double = ::snapHalfUnit,
): FrameSpec? {
    val start = forward(startLayout) ?: return null
    val w0 = startLayout.width.toDouble()
    val h0 = startLayout.height.toDouble()
    if (w0 <= 0.0 && h0 <= 0.0) return null
    // Drawn length per layout unit along each local axis: the node's scale and its ancestors'. It is measured
    // on a box with both sides, because a flat line has one without a length.
    val full = Rect(startLayout.topLeft, Size(startLayout.width.coerceAtLeast(1f), startLayout.height.coerceAtLeast(1f)))
    val drawn = forward(full) ?: return null
    val perUnitX = drawn.width.toDouble() / full.width
    val perUnitY = drawn.height.toDouble() / full.height
    if (perUnitX <= 1e-9 || perUnitY <= 1e-9) return null
    val localDx = deltaStage.dot(start.axisX) / perUnitX
    val localDy = deltaStage.dot(start.axisY) / perUnitY
    val local = computeResizedFrame(
        handle = handle,
        startFrame = FrameSpec(x = 0.0, y = 0.0, w = w0, h = h0),
        deltaStageX = localDx,
        deltaStageY = localDy,
        minHeightForWidth = minHeightForWidth,
        symmetric = symmetric,
        widthOnly = widthOnly,
        proportions = proportions,
        snap = snap,
    )
    val nextW = local.w ?: w0
    val nextH = local.h ?: heightForWidth?.invoke(nextW) ?: h0
    // Where the new box's top-left corner must land: the same point of the old turned frame.
    val target = start.origin + start.axisX * ((local.x ?: 0.0) * perUnitX).toFloat() + start.axisY * ((local.y ?: 0.0) * perUnitY).toFloat()
    // The turned frame's corner moves linearly with the frame's position: solve for the position.
    val base = Rect(startLayout.left, startLayout.top, startLayout.left + nextW.toFloat(), startLayout.top + nextH.toFloat())
    val step = maxOf(startLayout.width, startLayout.height, 1f)
    val o = forward(base)?.origin ?: return null
    val ox = forward(base.translate(step, 0f))?.origin ?: return null
    val oy = forward(base.translate(0f, step))?.origin ?: return null
    val jx = (ox - o) / step
    val jy = (oy - o) / step
    val need = target - o
    val det = jx.x.toDouble() * jy.y - jy.x.toDouble() * jx.y
    if (abs(det) < 1e-9) return null
    val moveX = (need.x.toDouble() * jy.y - jy.x.toDouble() * need.y) / det
    val moveY = (jx.x.toDouble() * need.y - need.x.toDouble() * jx.y) / det
    return FrameSpec(
        x = startLayout.left + moveX,
        y = startLayout.top + moveY,
        w = nextW,
        h = if (widthOnly) null else nextH,
    )
}

/**
 * Where the rotate angle tooltip goes: beside the pointer, below and to the right, as Keynote shows
 * it. It flips to the left or above the pointer when it would leave the stage.
 */
internal fun computePointerTooltipPlacement(
    pointer: Offset,
    tooltipSize: Size,
    stageSize: Size,
    gapPx: Float,
    marginPx: Float = 4f,
): Offset {
    var x = pointer.x + gapPx
    if (x + tooltipSize.width > stageSize.width - marginPx) x = pointer.x - gapPx - tooltipSize.width
    var y = pointer.y + gapPx
    if (y + tooltipSize.height > stageSize.height - marginPx) y = pointer.y - gapPx - tooltipSize.height
    val maxX = (stageSize.width - tooltipSize.width - marginPx).coerceAtLeast(marginPx)
    val maxY = (stageSize.height - tooltipSize.height - marginPx).coerceAtLeast(marginPx)
    return Offset(x.coerceIn(marginPx, maxX), y.coerceIn(marginPx, maxY))
}

/** What a stage handle's cursor shows: `rotate` while `⌘` (`Ctrl`) is held, otherwise `resize`. */
internal val StageHandleCursorKey = SemanticsPropertyKey<String>("StageHandleCursor")

internal var SemanticsPropertyReceiver.stageHandleCursor by StageHandleCursorKey

internal const val STAGE_HANDLE_CURSOR_ROTATE = "rotate"
internal const val STAGE_HANDLE_CURSOR_RESIZE = "resize"
