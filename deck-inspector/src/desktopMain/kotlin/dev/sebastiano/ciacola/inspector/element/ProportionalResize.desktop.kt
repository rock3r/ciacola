package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.effectiveStroke
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

/** What a corner drag with Shift held changes. */
internal enum class ProportionalSides {
    /** Both sides, by the same factor. */
    Both,

    /** Only the width: the element is a horizontal line, and its height is its thickness. */
    WidthOnly,

    /** Only the height: the element is a vertical line. */
    HeightOnly,
}

/** A frame this thin (stage units) is a line, see [dev.sebastiano.ciacola.document.LineRun.inFrame]. */
internal const val LINE_THICKNESS = 4.0

/** Steps of the search for the least scale that still holds a text. The last one is well under a stage unit. */
private const val TEXT_SCALE_STEPS = 14

internal val StageResizeHandle.isCorner: Boolean get() = localDirX != 0 && localDirY != 0

/**
 * What a drag with Shift changes on the authored frame [start]. A side of [lineThickness] or less beside a longer
 * one is the thickness of a line. It stays, because a line in a thicker frame draws as a diagonal.
 */
internal fun proportionalSidesOf(start: FrameSpec, lineThickness: Double = LINE_THICKNESS): ProportionalSides {
    val w = start.w ?: return ProportionalSides.Both
    val h = start.h ?: return ProportionalSides.Both
    return when {
        h <= 0.0 || (h <= lineThickness && w > lineThickness) -> ProportionalSides.WidthOnly
        w <= 0.0 || (w <= lineThickness && h > lineThickness) -> ProportionalSides.HeightOnly
        else -> ProportionalSides.Both
    }
}

/** The tallest frame that draws [nodeId] as a level line: a thick stroke makes it more than [LINE_THICKNESS]. */
internal fun DocumentElementInspectorController.lineThicknessOf(nodeId: String): Double {
    val node = chromeSlide()?.let { DocumentThemeResolver.findNode(it.nodes, nodeId) } ?: return LINE_THICKNESS
    val shape = JsonMergePatch.resolveNodeAtBeat(node, activeBeat).shape?.takeIf { it.geometry == ShapeGeometry.Line }
    return max(LINE_THICKNESS, (shape?.effectiveStroke?.width ?: 0.0) * 2.0)
}

/**
 * How many times larger than [w] × [h] the frame gets when the corner [handle] moves by ([dx], [dy]). The side that
 * the pointer pulls further, as a share of its own size, decides. So the pointer stays on one of the two dragged
 * edges and never ends outside the frame, and the size does not jump when the other side takes over.
 */
internal fun proportionalScale(handle: StageResizeHandle, w: Double, h: Double, dx: Double, dy: Double, symmetric: Boolean): Double {
    val growth = if (symmetric) 2.0 else 1.0
    return max(1.0 + growth * handle.localDirX * dx / w, 1.0 + growth * handle.localDirY * dy / h)
}

/**
 * The frame for a corner drag that keeps the proportions of [start]. The opposite corner stays in place, or the centre
 * with [symmetric]. Both sides stop together: at the scale where the first one reaches its minimum, or where the text
 * ([minHeightForWidth]) no longer fits. A side that starts below its minimum does not get smaller.
 */
internal fun computeProportionalFrame(
    handle: StageResizeHandle,
    start: FrameSpec,
    dx: Double,
    dy: Double,
    minWidth: Double,
    minHeight: Double,
    minHeightForWidth: ((Double) -> Double)?,
    symmetric: Boolean,
    snap: (Double) -> Double,
): FrameSpec {
    val x = start.x ?: 0.0
    val y = start.y ?: 0.0
    val w = start.w ?: return start
    val h = start.h ?: return start
    if (w <= 0.0 || h <= 0.0) return start // Drawn at scale 0: no proportions to keep.
    val least = leastProportionalScale(w, h, minWidth, minHeight, minHeightForWidth, snap)
    val scale = proportionalScale(handle, w, h, dx, dy, symmetric).coerceAtLeast(least)
    if (scale == 1.0) return FrameSpec(x = snap(x), y = snap(y), w = w, h = h)
    val nextW = snap(w * scale)
    val nextH = snap(h * scale)
    fun moved(from: Double, size: Double, nextSize: Double, dir: Int) = when {
        symmetric -> from + (size - nextSize) / 2.0
        dir < 0 -> from + size - nextSize
        else -> from
    }
    return FrameSpec(x = snap(moved(x, w, nextW, handle.localDirX)), y = snap(moved(y, h, nextH, handle.localDirY)), w = nextW, h = nextH)
}

/** The smallest scale of a [w] × [h] frame, never above 1: a text that does not fit at the start does not make the frame jump. */
private fun leastProportionalScale(
    w: Double,
    h: Double,
    minWidth: Double,
    minHeight: Double,
    heightForWidth: ((Double) -> Double)?,
    snap: (Double) -> Double,
): Double {
    val least = max((minWidth / w).coerceAtMost(1.0), (minHeight / h).coerceAtMost(1.0))
    if (heightForWidth == null) return least
    fun holdsText(scale: Double) = snap(h * scale) >= ceil(heightForWidth(snap(w * scale)) * 2.0) / 2.0
    if (holdsText(least)) return least
    if (!holdsText(1.0)) return 1.0
    var tooSmall = least
    var fits = 1.0
    repeat(TEXT_SCALE_STEPS) {
        val middle = (tooSmall + fits) / 2.0
        if (holdsText(middle)) fits = middle else tooSmall = middle
    }
    return fits
}

/** [heightAt], which measures each width only once. The search for the least scale asks for the same widths on every move. */
internal fun measuredOnce(heightAt: (Double) -> Double): (Double) -> Double {
    val known = HashMap<Double, Double>()
    return { width -> known.getOrPut(width) { heightAt(width) } }
}

/**
 * The snap correction for a corner drag that keeps the proportions of [start]. The snap sets one side and the other
 * follows it. Of the two sides, the one that changes the frame less wins. A snap that would move the other edge
 * further than the snap distance is left out, so a wide frame does not jump when its short side meets a guide.
 */
internal fun snapProportionalDelta(
    space: SmartGuideSpace?,
    start: Rect,
    handle: StageResizeHandle,
    dx: Double,
    dy: Double,
    viewportScale: Float,
    mods: PointerKeyboardModifiers,
): ResizeSnap {
    val w = start.width.toDouble()
    val h = start.height.toDouble()
    if (w <= 0.0 || h <= 0.0) return ResizeSnap(0.0, 0.0, isSmartGuideSnapSuppressed(mods))
    val pulled = proportionalScale(handle, w, h, dx, dy, symmetric = false)
    if (pulled <= 0.0) return ResizeSnap(0.0, 0.0, isSmartGuideSnapSuppressed(mods))
    fun deltaX(scale: Double) = handle.localDirX * w * (scale - 1.0)
    fun deltaY(scale: Double) = handle.localDirY * h * (scale - 1.0)
    val snap = snapResizeDelta(space, start, resizeEdgesFor(handle), deltaX(pulled), deltaY(pulled), viewportScale, mods)
    val reach = StageSmartGuideEngine.thresholdStage(SMART_GUIDE_THRESHOLD_SCREEN_PX, viewportScale).toDouble()
    fun change(scale: Double) = abs(scale - pulled) * max(w, h)
    val snapped = listOfNotNull(
        (pulled + handle.localDirX * snap.x / w).takeIf { snap.x != 0.0 },
        (pulled + handle.localDirY * snap.y / h).takeIf { snap.y != 0.0 },
    ).filter { it > 0.0 && change(it) <= reach + 1e-3 }.minByOrNull(::change)
        ?: return ResizeSnap(0.0, 0.0, snap.suppressed)
    return ResizeSnap(deltaX(snapped) - dx, deltaY(snapped) - dy, suppressed = false)
}
