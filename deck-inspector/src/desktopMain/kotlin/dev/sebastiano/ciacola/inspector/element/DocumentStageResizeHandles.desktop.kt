package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.ui.StudioPointerIcons
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import org.jetbrains.jewel.ui.theme.tooltipStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.input.pointer.isAltPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeDrawTransform
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.document.snapHalfUnit
import dev.sebastiano.ciacola.ui.inspectorAccent
import java.awt.Cursor
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.typography

/** The 8 interactive resize handles surrounding a selected stage node. */
enum class StageResizeHandle(
    val normX: Float,
    val normY: Float,
    val awtCursor: Int,
) {
    NW(0f, 0f, Cursor.NW_RESIZE_CURSOR),
    N(0.5f, 0f, Cursor.N_RESIZE_CURSOR),
    NE(1f, 0f, Cursor.NE_RESIZE_CURSOR),
    E(1f, 0.5f, Cursor.E_RESIZE_CURSOR),
    SE(1f, 1f, Cursor.SE_RESIZE_CURSOR),
    S(0.5f, 1f, Cursor.S_RESIZE_CURSOR),
    SW(0f, 1f, Cursor.SW_RESIZE_CURSOR),
    W(0f, 0.5f, Cursor.W_RESIZE_CURSOR),
}

/** -1 when [this] handle moves the left (or top) edge, 1 for the right (or bottom) edge, 0 for neither. */
private val StageResizeHandle.horizontalSign: Int
    get() = when (this) {
        StageResizeHandle.E, StageResizeHandle.NE, StageResizeHandle.SE -> 1
        StageResizeHandle.W, StageResizeHandle.NW, StageResizeHandle.SW -> -1
        StageResizeHandle.N, StageResizeHandle.S -> 0
    }

private val StageResizeHandle.verticalSign: Int
    get() = when (this) {
        StageResizeHandle.S, StageResizeHandle.SE, StageResizeHandle.SW -> 1
        StageResizeHandle.N, StageResizeHandle.NE, StageResizeHandle.NW -> -1
        StageResizeHandle.E, StageResizeHandle.W -> 0
    }

/**
 * Pure half-unit snapped frame calculation for dragging one of the 8 stage resize handles.
 * Opposite edges remain anchored when clamping at [minWidth] / [minHeight].
 *
 * [minHeightForWidth] gives a text frame's own floor: the height its text lays out to at a width.
 * The width is resolved first, then the height never goes below the text at that width, so the
 * outline never cuts through the glyphs. A drag that only narrows the frame grows it downward.
 *
 * With [symmetric] (`⌥` held) the opposite edge moves the other way, so the frame keeps its centre:
 * a side handle changes both sides of its axis and a corner changes all four sides.
 *
 * With [widthOnly] (a text box, whose height hugs its text) only the width changes and the result
 * has no height, so a text box never stores one.
 *
 * A side that starts below its minimum (a divider or a horizontal line, 4 units tall) stays as it is
 * until the drag takes it past the minimum, so a drag along the line does not make it thicker.
 *
 * With [proportions] (Shift held on a corner handle) the frame keeps its proportions, see
 * [computeProportionalFrame]. A line only gets longer or shorter.
 *
 * [snap] rounds the frame: to half units, or finer inside a scaled or rotated container, where a half
 * unit of the drawn frame is no half unit of the authored one (see [ContainerSpace.snap]).
 */
internal fun computeResizedFrame(
    handle: StageResizeHandle,
    startFrame: FrameSpec,
    deltaStageX: Double,
    deltaStageY: Double,
    minWidth: Double = 24.0,
    minHeight: Double = 24.0,
    minHeightForWidth: ((Double) -> Double)? = null,
    symmetric: Boolean = false,
    widthOnly: Boolean = false,
    proportions: ProportionalSides? = null,
    snap: (Double) -> Double = ::snapHalfUnit,
): FrameSpec {
    if (proportions != null && handle.isCorner && !widthOnly) {
        // A line: the drag across it changes nothing, and the thin side stays.
        fun alongLine(dx: Double, dy: Double) = computeResizedFrame(
            handle, startFrame, dx, dy, minWidth, minHeight, minHeightForWidth, symmetric, snap = snap,
        )
        return when (proportions) {
            ProportionalSides.WidthOnly -> alongLine(deltaStageX, 0.0)
            ProportionalSides.HeightOnly -> alongLine(0.0, deltaStageY)
            ProportionalSides.Both -> computeProportionalFrame(
                handle = handle,
                start = startFrame.copy(w = startFrame.w ?: 240.0, h = startFrame.h ?: 64.0),
                dx = deltaStageX,
                dy = deltaStageY,
                minWidth = minWidth,
                minHeight = minHeight,
                minHeightForWidth = minHeightForWidth,
                symmetric = symmetric,
                snap = snap,
            )
        }
    }
    val origX = startFrame.x ?: 0.0
    val origY = startFrame.y ?: 0.0
    val origW = startFrame.w ?: 240.0
    val origH = startFrame.h ?: 64.0
    val origRight = origX + origW
    val origBottom = origY + origH

    var nextX = origX
    var nextY = origY
    var nextW = origW
    var nextH = origH

    val growth = if (symmetric) 2.0 else 1.0
    val sx = handle.horizontalSign
    val keepsThinW = origW < minWidth && origW + growth * sx * deltaStageX < minWidth
    when {
        sx == 0 || keepsThinW -> Unit
        symmetric -> {
            nextW = snap((origW + 2.0 * sx * deltaStageX).coerceAtLeast(minWidth))
            nextX = origX + (origW - nextW) / 2.0
        }
        sx > 0 -> nextW = snap((origW + deltaStageX).coerceAtLeast(minWidth))
        else -> {
            val proposedX = snap(origX + deltaStageX)
            val clampedX = proposedX.coerceAtMost(origRight - minWidth)
            nextX = clampedX
            nextW = snap((origRight - clampedX).coerceAtLeast(minWidth))
        }
    }

    if (widthOnly) {
        val width = if (keepsThinW) origW else snap(nextW).coerceAtLeast(minWidth)
        return FrameSpec(x = snap(nextX), y = startFrame.y, w = width, h = null)
    }

    val textHeight = minHeightForWidth?.invoke(nextW) ?: 0.0
    // Rounded up to the half-unit grid so the snapped frame still holds the text.
    val textFloor = ceil(textHeight * 2.0) / 2.0
    val floorH = maxOf(minHeight, textFloor)
    val sy = handle.verticalSign
    val keepsThinH = origH < minHeight && origH + growth * sy * deltaStageY < minHeight && textHeight <= origH + SAME_SIZE_SLACK
    when {
        keepsThinH -> Unit
        sy == 0 -> nextH = nextH.coerceAtLeast(floorH)
        symmetric -> {
            nextH = snap((origH + 2.0 * sy * deltaStageY).coerceAtLeast(floorH))
            nextY = origY + (origH - nextH) / 2.0
        }
        sy > 0 -> nextH = snap((origH + deltaStageY).coerceAtLeast(floorH))
        else -> {
            val proposedY = snap(origY + deltaStageY)
            val clampedY = proposedY.coerceAtMost(origBottom - floorH)
            nextY = clampedY
            nextH = snap((origBottom - clampedY).coerceAtLeast(floorH))
        }
    }

    return FrameSpec(
        x = snap(nextX),
        y = snap(nextY),
        w = if (keepsThinW) origW else snap(nextW).coerceAtLeast(minWidth),
        h = if (keepsThinH) origH else snap(nextH).coerceAtLeast(floorH),
    )
}

/** Two sizes this close are the same: mapping a frame to the stage and back rounds it a little. */
private const val SAME_SIZE_SLACK = 0.01

/** The least width and height that [DocumentElementInspectorController.updateResizeGesture] writes. */
private const val LEAST_WRITTEN_SIZE = 16.0

/**
 * [next] without each size that is below [LEAST_WRITTEN_SIZE] at the [start] of the drag and has not
 * changed. The resize then leaves that size as the deck has it, and does not raise it to the least size.
 */
internal fun withoutUnchangedThinSizes(next: FrameSpec, start: FrameSpec): FrameSpec {
    fun keptThin(size: Double?, startSize: Double?) =
        size != null && startSize != null && startSize < LEAST_WRITTEN_SIZE && abs(size - startSize) < SAME_SIZE_SLACK
    return next.copy(
        w = next.w.takeUnless { keptThin(it, start.w) },
        h = next.h.takeUnless { keptThin(it, start.h) },
    )
}

/** The sizes that a row or a column takes from its children, because the deck gives it none. */
internal data class HuggedSizes(val width: Boolean = false, val height: Boolean = false)

/**
 * The [HuggedSizes] of [nodeId] on [beat]. A node with its own turn, scale or offset has none here: it turns
 * about its centre, so the frame that a resize computes is right only with both sizes.
 */
internal fun huggedSizesOf(slide: SlideSpec?, nodeId: String, beat: Int): HuggedSizes {
    val node = slide?.let { DocumentThemeResolver.findNode(it.nodes, nodeId) }?.let { JsonMergePatch.resolveNodeAtBeat(it, beat) }
    if (node == null || (node.row == null && node.column == null) || NodeDrawTransform.hasTransform(node)) return HuggedSizes()
    return HuggedSizes(width = node.frame?.w == null, height = node.frame?.h == null)
}

/**
 * This frame without each size of [hugged] that the resize leaves as it was at its [start]. A row or a
 * column whose width changes then still takes its height from its children. [snap] is how the resize rounds.
 */
internal fun FrameSpec.withoutHuggedSizes(hugged: HuggedSizes, start: FrameSpec?, snap: (Double) -> Double): FrameSpec {
    fun same(next: Double?, from: Double?) =
        next != null && from != null && (abs(next - from) < SAME_SIZE_SLACK || abs(next - snap(from)) < SAME_SIZE_SLACK)
    return copy(
        w = w.takeUnless { hugged.width && same(it, start?.w) },
        h = h.takeUnless { hugged.height && same(it, start?.h) },
    )
}

/**
 * This frame without the values that a resize leaves as they were at its [start], when [stored], the
 * frame that the build shows already, has them. All three are in stage units, and [snap] is how the
 * resize rounds. A resize on a later build then sets only what it changes there, and a later edit of
 * an earlier build still reaches the rest.
 */
internal fun FrameSpec.withoutUnchangedValues(start: FrameSpec, stored: FrameSpec?, snap: (Double) -> Double): FrameSpec {
    fun changed(next: Double?, from: Double?, own: Double?): Double? {
        val same = next != null && from != null && own != null &&
            abs(own - from) < SAME_SIZE_SLACK && (abs(next - snap(from)) < SAME_SIZE_SLACK || abs(next - from) < SAME_SIZE_SLACK)
        return next.takeUnless { same }
    }
    return FrameSpec(
        x = changed(x, start.x, stored?.x),
        y = changed(y, start.y, stored?.y),
        w = changed(w, start.w, stored?.w),
        h = changed(h, start.h, stored?.h),
    )
}

/**
 * Writes one step of a single-node resize: [next], in stage units, on the active build. On a later
 * build it leaves out what the resize did not change since [start] (see [withoutUnchangedValues]).
 */
internal fun DocumentElementInspectorController.writeResizedFrame(
    nodeId: String,
    next: FrameSpec,
    start: FrameSpec?,
    parentOrigin: Offset,
    space: ContainerSpace,
): Boolean {
    // As the resize began: the live document already has the last step of this drag.
    val stored = activeGestureStartDocument().takeIf { activeBeat > 0 }
        ?.let { slideIn(it) }
        ?.let { DocumentThemeResolver.findNode(it.nodes, nodeId) }
        ?.let { JsonMergePatch.resolveNodeAtBeat(it, activeBeat).frame }
        ?.let { it.copy(x = it.x?.plus(parentOrigin.x), y = it.y?.plus(parentOrigin.y)) }
    val written = if (start == null) next else next.withoutUnchangedValues(start, stored, space::snap)
    // Back where it started: take the last step away again.
    if (written == FrameSpec()) return applyMutation("Edit frame", useActiveGesture = true) { it }
    return setFrame(
        x = written.x?.let { it - parentOrigin.x },
        y = written.y?.let { it - parentOrigin.y },
        w = written.w,
        h = written.h,
        useActiveGesture = true,
        nodeId = nodeId,
        snap = space::snap,
    )
}

internal fun formatHalfUnit(value: Double): String {
    val snapped = snapHalfUnit(value)
    val rounded = snapped.roundToInt().toDouble()
    return if (abs(snapped - rounded) < 0.01) {
        String.format(Locale.US, "%.0f", rounded)
    } else {
        String.format(Locale.US, "%.1f", snapped)
    }
}

/** Visual handle size; the hit target is twice as large. */
internal val STAGE_HANDLE_SIZE = 8.dp

/** Gap between the selection frame and the inner edge of each handle, so handles never cover glyphs. */
internal val STAGE_HANDLE_OUTSET = 4.dp

/**
 * Center of [handle] in overlay pixels: pushed [outsetPx] + half a handle outside [box] along the
 * handle's outward normal (corners move diagonally), so the visual square never overlaps content.
 */
internal fun stageHandleCenter(handle: StageResizeHandle, box: Rect, outsetPx: Float, handlePx: Float): Offset {
    val push = outsetPx + handlePx / 2f
    val dirX = when (handle.normX) { 0f -> -1f; 1f -> 1f; else -> 0f }
    val dirY = when (handle.normY) { 0f -> -1f; 1f -> 1f; else -> 0f }
    return Offset(
        x = box.left + box.width * handle.normX + dirX * push,
        y = box.top + box.height * handle.normY + dirY * push,
    )
}

/**
 * The handles worth drawing on [box]: a mid-edge handle sits between two corners, so it is left out
 * when its edge is shorter than three handles and would only crowd the corners.
 */
internal fun visibleStageHandles(box: Rect, handlePx: Float): List<StageResizeHandle> {
    val minEdge = handlePx * 3f
    return StageResizeHandle.entries.filter { handle ->
        when (handle) {
            StageResizeHandle.N, StageResizeHandle.S -> box.width >= minEdge
            StageResizeHandle.E, StageResizeHandle.W -> box.height >= minEdge
            else -> true
        }
    }
}

/**
 * The handles to draw on a selected node. A text box only resizes its width, so it always gets the
 * E and W handles: there are no corner handles for them to crowd, even on a short box.
 *
 * The [weighted] size comes from the weight in the parent row or column. No handle changes it, so only
 * the two sides that change the other size get one: a corner would follow the pointer on one axis only.
 */
internal fun stageHandlesFor(box: Rect, handlePx: Float, isTextBox: Boolean, weighted: WeightedSide? = null): List<StageResizeHandle> = when {
    isTextBox && weighted == WeightedSide.Width -> emptyList()
    isTextBox || weighted == WeightedSide.Height -> SIDE_HANDLES
    weighted == WeightedSide.Width -> listOf(StageResizeHandle.N, StageResizeHandle.S)
    else -> visibleStageHandles(box, handlePx)
}

private val SIDE_HANDLES = listOf(StageResizeHandle.E, StageResizeHandle.W)
private val ALL_HANDLES = StageResizeHandle.entries.toSet()

/**
 * Collision-free dimension pill placement: tries centered below [selection], then centered
 * above, then inside its top-left corner, picking the first slot that fits inside the stage and
 * does not intersect any of [obstacles]. Falls back to the first slot that fits the stage.
 */
internal fun computeDimensionPillPlacement(
    selection: Rect,
    pillSize: Size,
    stageSize: Size,
    obstacles: List<Rect>,
    gapPx: Float,
    marginPx: Float = 4f,
): Offset {
    val centeredX = (selection.center.x - pillSize.width / 2f)
        .coerceIn(marginPx, (stageSize.width - pillSize.width - marginPx).coerceAtLeast(marginPx))
    val candidates = listOf(
        Offset(centeredX, selection.bottom + gapPx),
        Offset(centeredX, selection.top - gapPx - pillSize.height),
        Offset(selection.left + gapPx, selection.top + gapPx),
    )
    fun rectOf(o: Offset) = Rect(o.x, o.y, o.x + pillSize.width, o.y + pillSize.height)
    fun fits(r: Rect) = r.left >= marginPx - 0.5f && r.top >= marginPx - 0.5f &&
        r.right <= stageSize.width - marginPx + 0.5f && r.bottom <= stageSize.height - marginPx + 0.5f
    val fitting = candidates.filter { fits(rectOf(it)) }
    return fitting.firstOrNull { o -> obstacles.none { rectOverlapArea(rectOf(o), it) > 0.5f } }
        ?: fitting.firstOrNull()
        ?: Offset(
            selection.left.coerceIn(marginPx, (stageSize.width - pillSize.width - marginPx).coerceAtLeast(marginPx)),
            selection.top.coerceIn(marginPx, (stageSize.height - pillSize.height - marginPx).coerceAtLeast(marginPx)),
        )
}

/**
 * Interactive 8-point resize handles (`NW, N, NE, E, SE, S, SW, W`): 8dp squares drawn 4dp
 * outside the selection frame with a 16dp hit area, white fill, 1dp accent border and a 1dp
 * contrasting halo. Each drag is ONE undo step. With [groupStartRects] (2+ nodes) the frame is the
 * multi-selection union and dragging a handle resizes every node proportionally.
 *
 * The frame is where the node draws. For a node with its own `scale` (or `origin`, `rotation`,
 * `offset`), [drawnToLayout] maps drawn bounds back to the authored frame, so the dragged handle
 * stays under the pointer while the node's frame changes by the pointer delta divided by its scale.
 *
 * A drag that starts with the primary modifier down (`⌘` on macOS, `Ctrl` elsewhere) rotates
 * instead, as in Keynote: every selected node turns about its own centre by the angle the pointer
 * sweeps around the frame's centre, and Shift snaps to 45° steps. While the modifier is held over a
 * handle, the handle shows the rotate cursor. [rotateState] carries the angle readout to the stage.
 *
 * Shift on a corner handle keeps the proportions that the frame had when the drag began. Shift and
 * `⌥` are also read when they change without a pointer move, so the frame follows the key at once.
 *
 * The frame is at least 16 px on each side, so a thin node stays easy to grab. [drawnFrame] is where
 * that node, or the whole multi-selection, really draws, and a drag starts from it.
 *
 * With [turnedFrame] (a single node that draws turned), the handles sit on the turned frame, as in
 * Keynote, and a drag resizes the node along its own axes with the opposite handle held in place.
 */
@Composable
internal fun StageSelectionHandlesOverlay(
    nodeId: String,
    frameX: Double,
    frameY: Double,
    frameW: Double,
    frameH: Double,
    stageScale: Float,
    controller: DocumentElementInspectorController,
    groupStartRects: Map<String, Rect>? = null,
    drawnToLayout: ((Rect) -> Rect)? = null,
    rotateState: StageRotateState? = null,
    turnedFrame: StageTurnedFrame? = null,
    drawnFrame: Rect? = null,
) {
    val density = LocalDensity.current
    val handlePx = with(density) { STAGE_HANDLE_SIZE.toPx() }
    val outsetPx = with(density) { STAGE_HANDLE_OUTSET.toPx() }
    val hitSizeDp = STAGE_HANDLE_SIZE * 2
    val halfHitPx = with(density) { hitSizeDp.toPx() } * 0.5f
    val accent = inspectorAccent()
    val box = Rect(
        left = (frameX * stageScale).toFloat(),
        top = (frameY * stageScale).toFloat(),
        right = ((frameX + frameW) * stageScale).toFloat(),
        bottom = ((frameY + frameH) * stageScale).toFloat(),
    )
    val latestFrame by rememberUpdatedState(drawnFrame?.toFrameSpec() ?: FrameSpec(x = frameX, y = frameY, w = frameW, h = frameH))
    val latestScale by rememberUpdatedState(stageScale.coerceAtLeast(0.05f))
    val latestGroup by rememberUpdatedState(groupStartRects)
    val latestDrawnToLayout by rememberUpdatedState(drawnToLayout)
    val latestRotateState by rememberUpdatedState(rotateState)
    val latestTurned by rememberUpdatedState(turnedFrame.takeIf { groupStartRects == null })
    val turnedPx = latestTurned?.quad?.scaled(stageScale)
    // Whether the rotate modifier is down. Key presses update the window's modifiers, so the cursor
    // changes without a pointer move; pointer events over a handle also carry them. The latest wins.
    var rotateModifierDown by remember { mutableStateOf(false) }
    val windowInfo = LocalWindowInfo.current
    LaunchedEffect(windowInfo) {
        snapshotFlow { isStageRotateModifierDown(windowInfo.keyboardModifiers) }.collect { rotateModifierDown = it }
    }
    // The running resize: a modifier key changes it at once, also when the pointer rests.
    var resizeWithModifiers by remember { mutableStateOf<((PointerKeyboardModifiers) -> Unit)?>(null) }
    LaunchedEffect(windowInfo) {
        snapshotFlow { windowInfo.keyboardModifiers }.collect { resizeWithModifiers?.invoke(it) }
    }
    val rotateDragRunning = rotateState?.activeHandle?.first == nodeId
    val smartGuides = LocalStageSmartGuides.current
    // Read without build timing, so a Timeline bar drag does not recompose the handles (see chromeSlide).
    val textPayload = if (groupStartRects == null) controller.chromeSelectedText() else null
    // A text box hugs its text: only its width resizes, from the side handles.
    val isTextBox = textPayload?.isTextBox == true
    val latestIsTextBox by rememberUpdatedState(isTextBox)
    // A text area never shrinks below its text at the frame's width (#191), unless its text shrinks to fit.
    val textHeights = controller.textHeightMeasurer
    val floorPayload = textPayload?.takeIf { !it.isTextBox && !it.shrinksToFit }
    val latestTextFloor by rememberUpdatedState(
        if (textHeights != null && floorPayload != null) { width: Double -> textHeights.heightAt(floorPayload, width) } else null,
    )
    // A text box is as tall as its text at the frame's width, so a new width can change its height too.
    val boxPayload = textPayload?.takeIf { it.isTextBox }
    val latestTextBoxHeight by rememberUpdatedState(
        if (textHeights != null && boxPayload != null) { width: Double -> textHeights.heightAt(boxPayload, width) } else null,
    )

    // Keyed: side handles come and go as a drag reshapes the frame, and the dragged handle keeps its gesture.
    // A turned frame's edges are its own sides, not the axis-aligned box around it.
    val edgeBox = turnedPx?.let { Rect(0f, 0f, it.width, it.height) } ?: box
    // Together, elements lose the handles of a size only when the weight sets it for all of them.
    val weighted = (groupStartRects?.keys ?: setOf(nodeId)).mapTo(HashSet()) {
        if (turnedPx != null) weightedSideOf(controller.chromeSlide(), it, controller.activeBeat) else controller.weightedStageSideOf(it)
    }.singleOrNull()
    // A row or a column keeps some edges of its child in place, and a handle there would move the far side.
    // A drag can change which edges those are, so it goes on with the handles it began with.
    var edgesInDrag by remember(nodeId) { mutableStateOf<Set<StageResizeHandle>?>(null) }
    val movingEdges = edgesInDrag
        ?: (if (groupStartRects == null) controller.handlesWithMovingEdges(nodeId, turned = turnedPx != null) else null)
        ?: ALL_HANDLES
    val latestMovingEdges by rememberUpdatedState(movingEdges)
    val sized = stageHandlesFor(edgeBox, handlePx, isTextBox, weighted).filter { it in movingEdges }
    // With no size to change, there are handles only while the rotate modifier is down.
    val handles = sized.ifEmpty { if (rotateModifierDown) SIDE_HANDLES else emptyList() }.let { shown ->
        // A rotate drag keeps its handle even when the turned bounds would hide it.
        val rotating = rotateState?.activeHandle?.takeIf { (owner, h) -> owner == nodeId && h !in shown }?.second
        if (rotating != null) shown + rotating else shown
    }
    for (handle in handles) key(handle) {
        val center = turnedPx?.let { stageHandleCenter(handle, it, outsetPx, handlePx) } ?: stageHandleCenter(handle, box, outsetPx, handlePx)
        val showRotate = rotateModifierDown || rotateDragRunning
        val resizeCursor = turnedPx?.let { resizeCursorFor(stageHandleDirection(handle, it)) } ?: handle.awtCursor
        val resizeIcon = StudioPointerIcons.predefined(resizeCursor)
        val icon = if (showRotate) StageRotateCursor.pointerIcon else resizeIcon
        // The hit box moves while a rotation turns the drawn bounds; the drag reads where it is now.
        val latestHitOrigin by rememberUpdatedState(Offset(center.x - halfHitPx, center.y - halfHitPx))
        Box(
            modifier = Modifier
                .offset { IntOffset((center.x - halfHitPx).roundToInt(), (center.y - halfHitPx).roundToInt()) }
                .size(hitSizeDp)
                .semantics { stageHandleCursor = if (showRotate) STAGE_HANDLE_CURSOR_ROTATE else STAGE_HANDLE_CURSOR_RESIZE }
                .pointerHoverIcon(icon)
                .pointerInput(Unit) {
                    // Hover and drag events carry the modifiers too; they never consume anything.
                    awaitPointerEventScope {
                        while (true) {
                            rotateModifierDown = isStageRotateModifierDown(awaitPointerEvent(PointerEventPass.Initial).keyboardModifiers)
                        }
                    }
                }
                // The slide too: the next one often has an element with the same ID, and this drag is not for that one.
                .pointerInput(controller.activeSlideId, nodeId, handle) {
                    var gestureOpen = false
                    var rotateDrag: StageRotateDrag? = null
                    try {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
                            if (controller.inlineEditingNodeId != null || controller.store.isReadOnly) {
                                return@awaitEachGesture
                            }
                            down.consume()
                            rotateDrag = null
                            val startFrame = latestFrame
                            // A rotation follows the pointer around the frame's centre, in overlay px.
                            var pointer = down.position + latestHitOrigin
                            val startPointer = pointer
                            val pivot = Offset(
                                ((startFrame.x ?: 0.0) + (startFrame.w ?: 0.0) / 2.0).toFloat() * latestScale,
                                ((startFrame.y ?: 0.0) + (startFrame.h ?: 0.0) / 2.0).toFloat() * latestScale,
                            )
                            var lastShift = false
                            // Multi-selection: resize the union proportionally (one undo step).
                            val group = latestGroup?.takeIf { it.size > 1 }
                            // A turned node resizes along its own axes, from its authored frame.
                            // A node its container places has no such frame: its box is worked out from what the stage measured.
                            val measured = controller.measuredResizeBox(nodeId)
                            val turned = latestTurned.takeIf { group == null }?.let { frame ->
                                measured?.let { StageTurnedFrame(frame.quad, it.layout, it::turnedQuad) } ?: frame
                            }
                            // Drawn bounds to authored frame; a text box's frame has no height, so it maps with [boxHeight], the height it draws at.
                            val toLayout: ((Rect) -> Rect)? = if (measured != null) {
                                { drawn -> NodeDrawTransform.layoutForDrawn(measured::drawnBounds, measured.layout, drawn) }
                            } else {
                                latestDrawnToLayout.takeIf { group == null }
                            }
                            fun layoutFrameOf(drawn: FrameSpec, boxHeight: Double? = startFrame.h): FrameSpec {
                                val map = toLayout ?: return drawn
                                val r = map(drawn.copy(h = drawn.h ?: boxHeight).toRect())
                                val x = r.left.toDouble()
                                val y = r.top.toDouble()
                                val w = r.width.toDouble()
                                val h = r.height.toDouble()
                                return FrameSpec(x = x, y = y, w = w, h = if (drawn.h == null) null else h)
                            }
                            val startLayout = layoutFrameOf(startFrame)
                            // The text floor is measured on the authored frame, then drawn at the node's scale.
                            val drawnPerLayoutY = ((startFrame.h ?: 0.0) / (startLayout.h ?: 0.0)).takeIf { it.isFinite() && it > 0.0 } ?: 1.0
                            val drawnPerLayoutX = ((startFrame.w ?: 0.0) / (startLayout.w ?: 0.0)).takeIf { it.isFinite() && it > 0.0 } ?: 1.0
                            // No smaller than what the controller writes: it would widen the frame again and move the edge that must stay put.
                            val minDrawnW = maxOf(24.0, LEAST_WRITTEN_SIZE * drawnPerLayoutX)
                            val minDrawnH = maxOf(24.0, LEAST_WRITTEN_SIZE * drawnPerLayoutY)
                            val space = ContainerSpace.of(controller.activeSlide(), controller.activeBeat, nodeId)
                            fun drawnHeights(heightAt: (Double) -> Double): (Double) -> Double = if (toLayout == null) {
                                heightAt
                            } else {
                                { drawnWidth -> heightAt(layoutFrameOf(startFrame.copy(w = drawnWidth)).w ?: drawnWidth) * drawnPerLayoutY }
                            }
                            val textFloor = latestTextFloor?.let { measuredOnce(drawnHeights(it)) }
                            val turnedTextFloor = latestTextFloor?.let(::measuredOnce)
                            val textBoxHeight = latestTextBoxHeight?.let { drawnHeights(it) }
                            val startUnion = Rect(
                                (startFrame.x ?: 0.0).toFloat(),
                                (startFrame.y ?: 0.0).toFloat(),
                                ((startFrame.x ?: 0.0) + (startFrame.w ?: 0.0)).toFloat(),
                                ((startFrame.y ?: 0.0) + (startFrame.h ?: 0.0)).toFloat(),
                            )
                            var accumStageX = 0.0
                            var accumStageY = 0.0
                            var dragged = false
                            var lastSymmetric = false
                            var lastProportions: ProportionalSides? = null
                            var lastPointerModifiers = currentEvent.keyboardModifiers
                            // What Shift keeps, from the frame at the start. A line keeps its thickness.
                            val keptSides = if (!handle.isCorner) {
                                null
                            } else if (group != null) {
                                proportionalSidesOf(startFrame)
                            } else {
                                proportionalSidesOf(turned?.layout?.toFrameSpec() ?: startLayout, controller.lineThicknessOf(nodeId))
                            }
                            val guideSpace = smartGuides?.resizeSpace(group?.keys ?: setOf(nodeId))
                            // `⌥` resizes around the centre and Shift keeps the proportions. Both are read on every
                            // event and when a key changes, so they toggle mid-drag.
                            fun resizeTo(mods: PointerKeyboardModifiers, moved: Boolean) {
                                // Esc has ended the gesture: a key must not open a new one.
                                if (!dragged || !gestureOpen || !controller.hasActiveTransaction) return
                                val symmetric = mods.isAltPressed
                                val proportions = keptSides.takeIf { mods.isShiftPressed }
                                if (!moved && symmetric == lastSymmetric && proportions == lastProportions) return
                                lastSymmetric = symmetric
                                lastProportions = proportions
                                if (turned != null) {
                                    // Along the node's own axes; smart guides follow axis-aligned edges, so they stay off.
                                    computeTurnedResizedFrame(
                                        handle = handle,
                                        startLayout = turned.layout,
                                        forward = turned.forward,
                                        deltaStage = Offset(accumStageX.toFloat(), accumStageY.toFloat()),
                                        minHeightForWidth = turnedTextFloor,
                                        heightForWidth = latestTextBoxHeight,
                                        symmetric = symmetric,
                                        widthOnly = latestIsTextBox,
                                        proportions = proportions,
                                        snap = space::snap,
                                    )?.let { controller.updateResizeGesture(nodeId, withoutUnchangedThinSizes(it, turned.layout.toFrameSpec())) }
                                    return
                                }
                                val edges = resizeEdgesFor(handle, symmetric)
                                // A symmetric resize moves both edges of an axis, so it shows guides but does not snap.
                                val snap = if (symmetric) {
                                    ResizeSnap(0.0, 0.0, isSmartGuideSnapSuppressed(mods))
                                } else if (proportions == ProportionalSides.Both) {
                                    snapProportionalDelta(guideSpace, startUnion, handle, accumStageX, accumStageY, latestScale, mods)
                                } else {
                                    snapResizeDelta(guideSpace, startUnion, edges, accumStageX, accumStageY, latestScale, mods)
                                }
                                val widthOnly = group == null && latestIsTextBox
                                val next = computeResizedFrame(
                                    handle,
                                    startFrame,
                                    accumStageX + snap.x,
                                    accumStageY + snap.y,
                                    minWidth = minDrawnW,
                                    minHeight = minDrawnH,
                                    minHeightForWidth = if (group == null) textFloor else null,
                                    symmetric = symmetric,
                                    widthOnly = widthOnly,
                                    proportions = proportions,
                                    snap = space::snap,
                                )
                                // A text box's frame has no height; its guides use the height it renders at.
                                val guideRect = if (widthOnly) next.copy(h = startFrame.h).toRect() else next.toRect()
                                smartGuides?.guides = if (guideSpace == null || snap.suppressed) {
                                    SmartGuides.None
                                } else {
                                    StageSmartGuideEngine.resizeGuides(guideSpace, guideRect, edges)
                                }
                                if (group != null) {
                                    val nx = (next.x ?: 0.0).toFloat()
                                    val ny = (next.y ?: 0.0).toFloat()
                                    val nextUnion = Rect(nx, ny, nx + (next.w ?: 0.0).toFloat(), ny + (next.h ?: 0.0).toFloat())
                                    controller.updateGroupResizeGesture(startUnion, nextUnion, group)
                                } else {
                                    val boxHeight = next.w?.let { textBoxHeight?.invoke(it) } ?: startFrame.h
                                    controller.updateResizeGesture(nodeId, withoutUnchangedThinSizes(layoutFrameOf(next, boxHeight), startLayout))
                                }
                            }
                            while (true) {
                                val event = awaitPointerEvent(pass = PointerEventPass.Main)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    change.consume()
                                    smartGuides?.clear()
                                    if (dragged && gestureOpen) {
                                        gestureOpen = false
                                        val rotating = rotateDrag
                                        when {
                                            rotating != null -> rotating.end(commit = true)
                                            group != null -> controller.endGroupResizeGesture(commit = true)
                                            else -> controller.commitResizeGesture()
                                        }
                                    }
                                    break
                                }
                                val delta = change.positionChange()
                                if (delta != Offset.Zero) {
                                    change.consume()
                                    accumStageX += delta.x / latestScale
                                    accumStageY += delta.y / latestScale
                                    pointer += delta
                                    if (!dragged) {
                                        dragged = true
                                        edgesInDrag = latestMovingEdges
                                        gestureOpen = if (isStageRotateModifierDown(event.keyboardModifiers)) {
                                            // A selected node inside a selected container turns with it, and only once.
                                            val ids = DocumentElementArrangeOps.topMostIds(controller.activeSlide(), group?.keys ?: setOf(nodeId))
                                            val drag = StageRotateDrag(controller, latestRotateState, pivot, startPointer, controller.resolvedRotations(ids))
                                            rotateDrag = drag
                                            drag.begin().also { open ->
                                                if (open) latestRotateState?.activeHandle = nodeId to handle
                                            }
                                        } else if (group != null) {
                                            controller.beginGroupResizeGesture(group.size)
                                        } else if (turned != null) {
                                            controller.beginResizeGesture(nodeId, turned.layout.toFrameSpec())
                                        } else {
                                            controller.beginResizeGesture(nodeId, startLayout)
                                        }
                                        if (gestureOpen && rotateDrag == null) resizeWithModifiers = { resizeTo(it, moved = false) }
                                    }
                                }
                                // Esc, or a deck that another program changed, ended the gesture: the rest of this drag does nothing.
                                // Without this check the next move would open a new gesture and the release would commit it.
                                if (dragged && gestureOpen && !controller.hasActiveTransaction) {
                                    gestureOpen = false
                                    smartGuides?.clear()
                                    rotateDrag?.end(commit = false)
                                    when {
                                        group != null -> controller.endGroupResizeGesture(commit = false)
                                        rotateDrag == null -> controller.cancelResizeGesture() // Esc has ended the preview, a changed deck has not.
                                    }
                                }
                                // Rotating: Shift snaps to 45° steps; it is read on every event, so it toggles mid-drag.
                                val rotating = rotateDrag
                                if (rotating != null) {
                                    val shift = event.keyboardModifiers.isShiftPressed
                                    if (gestureOpen && (delta != Offset.Zero || shift != lastShift)) {
                                        lastShift = shift
                                        rotating.update(pointer, snapToSteps = shift)
                                    }
                                    continue
                                }
                                // When the frame changes under a resting pointer, Compose sends the last pointer event again, with
                                // its old modifiers. Only a move or new modifiers count, or it would undo a key press.
                                val mods = event.keyboardModifiers
                                if (delta != Offset.Zero || mods != lastPointerModifiers) resizeTo(mods, moved = delta != Offset.Zero)
                                lastPointerModifiers = mods
                            }
                            edgesInDrag = null
                            resizeWithModifiers = null
                        }
                    } finally {
                        smartGuides?.clear()
                        if (gestureOpen) {
                            edgesInDrag = null
                            resizeWithModifiers = null
                            gestureOpen = false
                            val rotating = rotateDrag
                            if (rotating != null) {
                                rotating.end(commit = false)
                            } else if (latestGroup?.takeIf { it.size > 1 } != null) {
                                controller.endGroupResizeGesture(commit = false)
                            } else {
                                controller.cancelResizeGesture()
                            }
                        }
                    }
                }
                .testTag("ciacola-stage-resize-handle-$nodeId-${handle.name}"),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    // On a turned frame the squares turn with it, as in Keynote.
                    .then(if (turnedPx != null) Modifier.rotate(turnedPx.angleDegrees.toFloat()) else Modifier)
                    .size(STAGE_HANDLE_SIZE + 2.dp)
                    // jewel-exception: the handle is drawn over slide content, not over a Studio panel
                    .background(Color(0x99000000), RoundedCornerShape(2.dp))
                    .padding(1.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(STAGE_HANDLE_SIZE)
                        .background(Color.White, RoundedCornerShape(1.dp))
                        .border(1.dp, accent, RoundedCornerShape(1.dp)),
                )
            }
        }
    }
}

/**
 * The live position or `W × H` readout shown ONLY while dragging or resizing, placed collision-free
 * (below, then above, then inside the top-left corner of [selectionPx]). It is drawn as a stock
 * Jewel tooltip surface: the theme's tooltip colours, corner, border, padding and shadow.
 *
 * With [pointerPx] (a rotate drag), it sits beside the pointer instead, as Keynote's angle tooltip does.
 */
@Composable
internal fun StageDimensionPill(
    text: String,
    selectionPx: Rect,
    overlaySizePx: IntSize,
    obstaclesPx: List<Rect>,
    pointerPx: Offset? = null,
) {
    val density = LocalDensity.current
    val tooltip = JewelTheme.tooltipStyle
    val shape = RoundedCornerShape(tooltip.metrics.cornerSize)
    val padding = tooltip.metrics.contentPadding
    val pillSize = with(density) {
        val horizontal = padding.calculateLeftPadding(LayoutDirection.Ltr) + padding.calculateRightPadding(LayoutDirection.Ltr)
        val vertical = padding.calculateTopPadding() + padding.calculateBottomPadding()
        Size((text.length * 6.5f).dp.toPx() + horizontal.toPx(), 16.dp.toPx() + vertical.toPx())
    }
    val stageSize = Size(overlaySizePx.width.toFloat(), overlaySizePx.height.toFloat())
    val placement = if (pointerPx != null) {
        // Clear of the cursor's own drawing, which is about 24 dp across around the hot spot.
        computePointerTooltipPlacement(pointerPx, pillSize, stageSize, gapPx = with(density) { 16.dp.toPx() })
    } else {
        computeDimensionPillPlacement(
            selection = selectionPx,
            pillSize = pillSize,
            stageSize = stageSize,
            obstacles = obstaclesPx,
            gapPx = with(density) { (STAGE_HANDLE_OUTSET + STAGE_HANDLE_SIZE + 4.dp).toPx() },
        )
    }
    Box(
        modifier = Modifier
            .offset { IntOffset(placement.x.roundToInt(), placement.y.roundToInt()) }
            .shadow(tooltip.metrics.shadowSize, shape, ambientColor = tooltip.colors.shadow, spotColor = tooltip.colors.shadow)
            .background(tooltip.colors.background, shape)
            .border(tooltip.metrics.borderWidth, tooltip.colors.border, shape)
            .padding(padding)
            .testTag("ciacola-stage-dimension-pill"),
    ) {
        Text(
            text = text,
            style = JewelTheme.typography.small.copy(fontFeatureSettings = "tnum"),
            color = tooltip.colors.content,
            maxLines = 1,
        )
    }
}

/** The selected node's text at the active build, read from [DocumentElementInspectorController.chromeSlide]. */
private fun DocumentElementInspectorController.chromeSelectedText(): TextPayload? {
    val id = selectedNodeId ?: return null
    val node = chromeSlide()?.let { DocumentThemeResolver.findNode(it.nodes, id) } ?: return null
    return JsonMergePatch.resolveNodeAtBeat(node, activeBeat).text
}
