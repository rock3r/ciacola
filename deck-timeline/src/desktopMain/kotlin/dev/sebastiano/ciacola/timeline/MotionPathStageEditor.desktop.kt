package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MotionPath
import dev.sebastiano.ciacola.document.MotionPath.Segment
import dev.sebastiano.ciacola.document.MotionPathEditing
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.theme.LocalDeckTheme

/**
 * The motion path the stage editor shows: one `change` build of one node on the presented slide.
 * [path] is `null` for a straight move (a build that only changes the `frame`), which shows a
 * straight line with one bend handle halfway along. Points are in path units: stage units
 * relative to [origin], the node's centre when the build starts.
 */
internal data class MotionPathEditTarget(
    val ref: MotionPathBuildRef,
    val origin: MotionPath.Point,
    val path: MotionPath?,
    val straightEnd: MotionPath.Point?,
    val stageWidth: Float,
    val stageHeight: Float,
    val editable: Boolean,
)

/** What a press on the motion path overlay grabbed. [point] is where the grabbed point is now. */
internal data class MotionPathHit(val kind: Kind, val handleIndex: Int, val point: MotionPath.Point) {
    enum class Kind { Anchor, Control, Bend }
}

/**
 * Picks the build whose path the stage shows, on the presented slide:
 * - one element selected on the stage: that element;
 * - nothing selected on the stage: the element of the selected timeline row;
 * - several elements selected on the stage, or several timeline rows selected: no path, so a drag
 *   can never edit one path while several things look selected.
 *
 * The build is the selected timeline row when it is that element's path or move, or else the
 * element's first `change` build with a `path`, or else its first `change` build that moves it.
 * Only top-level nodes with an explicit frame get a path (as before), and a build that neither
 * moves the node nor has a path shows nothing.
 */
internal fun motionPathEditTarget(
    doc: DeckDocument,
    presentedSlideId: String?,
    selectedTrack: DocumentTimelineTrackRef?,
    stageSelectedNodeIds: Set<String>,
    readOnly: Boolean,
    severalTimelineRows: Boolean = false,
): MotionPathEditTarget? {
    if (stageSelectedNodeIds.size > 1 || severalTimelineRows) return null
    val slideId = presentedSlideId ?: return null
    val slide = doc.slides.firstOrNull { it.id == slideId } ?: return null
    val track = (selectedTrack as? DocumentTimelineTrackRef.SlideBuildTrack)?.takeIf { it.slideId == slideId }
    val nodeId = stageSelectedNodeIds.firstOrNull() ?: track?.nodeId ?: return null
    val node = slide.nodes.firstOrNull { it.id == nodeId } ?: return null
    fun hasPath(i: Int) = DocumentTimelineMotionPathEdits.pathBuild(node, i) != null
    fun isStraight(i: Int) = DocumentTimelineMotionPathEdits.straightMoveEnd(node, i) != null
    val buildIndex = track?.takeIf { it.nodeId == nodeId && (hasPath(it.buildIndex) || isStraight(it.buildIndex)) }?.buildIndex
        ?: node.builds.indices.firstOrNull(::hasPath)
        ?: node.builds.indices.firstOrNull(::isStraight)
        ?: return null
    return targetFor(doc, slideId, node, buildIndex, readOnly)
}

private fun targetFor(doc: DeckDocument, slideId: String, node: NodeSpec, buildIndex: Int, readOnly: Boolean): MotionPathEditTarget? {
    val before = JsonMergePatch.resolveNodeBeforeBuild(node, buildIndex).frame ?: return null
    val x = before.x ?: return null
    val y = before.y ?: return null
    val path = DocumentTimelineMotionPathEdits.pathBuild(node, buildIndex)?.second
    val straight = if (path == null) DocumentTimelineMotionPathEdits.straightMoveEnd(node, buildIndex) ?: return null else null
    return MotionPathEditTarget(
        ref = MotionPathBuildRef(slideId, node.id, buildIndex),
        origin = MotionPath.Point(x + (before.w ?: 0.0) / 2.0, y + (before.h ?: 0.0) / 2.0),
        path = path,
        straightEnd = straight,
        stageWidth = doc.stage.width.toFloat().coerceAtLeast(1f),
        stageHeight = doc.stage.height.toFloat().coerceAtLeast(1f),
        editable = !readOnly,
    )
}

/** Maps path points to the pixels of an overlay of [size] and back. */
internal class MotionPathScreen(target: MotionPathEditTarget, size: Size) {
    private val ox = target.origin.x
    private val oy = target.origin.y
    val scaleX = size.width / target.stageWidth
    val scaleY = size.height / target.stageHeight

    fun toScreen(p: MotionPath.Point) = Offset(((ox + p.x) * scaleX).toFloat(), ((oy + p.y) * scaleY).toFloat())

    fun toPathDelta(delta: Offset) = MotionPath.Point(delta.x.toDouble() / scaleX, delta.y.toDouble() / scaleY)
}

/** The points a press can grab on [target], in hit-test priority order: anchors, controls, bend. */
internal fun motionPathHandles(target: MotionPathEditTarget): List<MotionPathHit> {
    val path = target.path
    if (path == null) {
        val end = target.straightEnd ?: return emptyList()
        return listOf(MotionPathHit(MotionPathHit.Kind.Bend, -1, MotionPath.Point(end.x / 2.0, end.y / 2.0)))
    }
    val anchors = ArrayList<MotionPathHit>()
    val controls = ArrayList<MotionPathHit>()
    for (h in path.handles()) {
        if (h.isAnchor) {
            anchors += MotionPathHit(MotionPathHit.Kind.Anchor, h.index, h.point)
        } else if (!controlSitsOnItsAnchor(path, h.index)) {
            // A control pulled back onto its anchor (a corner) hides under it, as in other editors.
            controls += MotionPathHit(MotionPathHit.Kind.Control, h.index, h.point)
        }
    }
    return anchors + controls
}

private fun controlSitsOnItsAnchor(path: MotionPath, handleIndex: Int): Boolean {
    val loc = MotionPathEditing.locate(path, handleIndex) ?: return false
    val seg = path.segments[loc.segmentIndex] as? Segment.Cubic ?: return false
    return if (loc.local == 0) seg.c1 == MotionPathEditing.startOf(path, loc.segmentIndex) else seg.c2 == seg.end
}

/**
 * The handle under [pos] on an overlay of [size], or `null`. Anchors win over controls, and
 * controls over the bend handle; inside one kind the nearest wins. A read-only deck grabs nothing.
 */
internal fun hitTestMotionPath(target: MotionPathEditTarget, size: Size, pos: Offset, radiusPx: Float): MotionPathHit? {
    if (!target.editable) return null
    val screen = MotionPathScreen(target, size)
    return motionPathHandles(target)
        .groupBy { it.kind }
        .toSortedMap()
        .values
        .firstNotNullOfOrNull { group ->
            group
                .map { it to (screen.toScreen(it.point) - pos).getDistance() }
                .filter { it.second <= radiusPx }
                .minByOrNull { it.second }
                ?.first
        }
}

/** What the overlay does to the document. The composable wires it to the timeline controller. */
internal interface MotionPathEditorActions {
    /** Opens one undoable gesture for a drag. `false` when the deck cannot be edited now. */
    fun begin(): Boolean

    /** Whether the drag's gesture is still open (Esc cancels it). */
    fun isActive(): Boolean

    fun drag(target: MotionPathEditTarget, hit: MotionPathHit, to: MotionPath.Point, keepOnTangent: Boolean)

    fun end()
}

/**
 * The path a drag writes when the pointer is at [to]. It is computed from [start], the path as the
 * gesture began, never from the path the previous event wrote. So the result depends only on where
 * the pointer is, not on how many events the drag took: the Shift direction, the smooth mirror and
 * the controls an anchor carries all come from the path the author grabbed.
 */
internal fun motionPathDragResult(start: MotionPath, hit: MotionPathHit, to: MotionPath.Point, keepOnTangent: Boolean): MotionPath? =
    when (hit.kind) {
        MotionPathHit.Kind.Anchor -> MotionPathEditing.moveAnchor(start, hit.handleIndex, to)
        MotionPathHit.Kind.Control -> MotionPathEditing.moveControl(start, hit.handleIndex, to, keepOnTangent)
        MotionPathHit.Kind.Bend -> null
    }

internal class ControllerMotionPathActions(private val controller: DocumentTimelineController) : MotionPathEditorActions {
    override fun begin(): Boolean = controller.beginGesture(MOTION_PATH_EDIT_LABEL)

    override fun isActive(): Boolean = controller.hasActiveGesture

    override fun drag(target: MotionPathEditTarget, hit: MotionPathHit, to: MotionPath.Point, keepOnTangent: Boolean) {
        // [target] is the snapshot taken when the press landed, so its path is the gesture's start.
        val start = target.path
        if (hit.kind == MotionPathHit.Kind.Bend || start == null) {
            // A bend is computed from the build's frame, which the bend never changes.
            controller.bendStraightMove(target.ref, to)
            return
        }
        controller.editMotionPath(target.ref, MOTION_PATH_EDIT_LABEL, useActiveGesture = true) {
            motionPathDragResult(start, hit, to, keepOnTangent)
        }
    }

    override fun end() = controller.commitActiveGesture()
}

/**
 * The motion path of the selected element on the stage, with its points and curve controls, drawn
 * and hit-tested by one modifier node (no composable per handle). It reads the document only in
 * the draw and pointer passes, so a drag or a document change redraws it without recomposing the
 * stage. Presses that miss every handle pass through to the stage, so selecting and moving
 * elements works as before. Each drag is one undo step.
 */
@Composable
internal fun MotionPathStageEditor(
    controller: DocumentTimelineController,
    stageSelectedNodeIds: Set<String>,
    modifier: Modifier = Modifier,
) {
    val color = LocalDeckTheme.current.colors.motionPathPreview
    val selection = rememberUpdatedState(stageSelectedNodeIds)
    val target = remember(controller) {
        {
            motionPathEditTarget(
                doc = controller.store.document,
                presentedSlideId = controller.currentPresentedSlideId,
                selectedTrack = controller.selectedTrackRef(),
                stageSelectedNodeIds = selection.value,
                readOnly = controller.store.isReadOnly,
                severalTimelineRows = controller.hasMultiRowSelection,
            )
        }
    }
    val actions = remember(controller) { ControllerMotionPathActions(controller) }
    Spacer(
        modifier
            .fillMaxSize()
            // Its own layer, so stage redraws during playback do not run this draw block.
            .graphicsLayer()
            .testTag(MOTION_PATH_OVERLAY_TAG)
            .then(MotionPathEditorElement(target, actions, color)),
    )
}

/** Test tag of the stage motion path editor. */
const val MOTION_PATH_OVERLAY_TAG = "ciacola-motion-path-overlay"

/** Handles take presses within this distance of their centre: a 24 dp target. */
internal val MOTION_PATH_HIT_RADIUS = 12.dp

private data class MotionPathEditorElement(
    val target: () -> MotionPathEditTarget?,
    val actions: MotionPathEditorActions,
    val color: Color,
) : ModifierNodeElement<MotionPathEditorNode>() {
    override fun create() = MotionPathEditorNode(target, actions, color)

    override fun update(node: MotionPathEditorNode) {
        node.target = target
        node.actions = actions
        node.color = color
        node.invalidateDraw()
    }
}

private class MotionPathEditorNode(
    var target: () -> MotionPathEditTarget?,
    var actions: MotionPathEditorActions,
    var color: Color,
) : Modifier.Node(), DrawModifierNode, PointerInputModifierNode, CompositionLocalConsumerModifierNode {

    private class Drag(
        val pointer: PointerId,
        val target: MotionPathEditTarget,
        val hit: MotionPathHit,
        val pressedAt: Offset,
        val size: Size,
    ) {
        var started = false
        var abandoned = false
    }

    private var drag: Drag? = null

    override fun ContentDrawScope.draw() {
        drawContent()
        val t = target() ?: return
        drawMotionPath(t, color, highlighted = drag?.takeIf { it.started }?.hit)
    }

    // Siblings under the overlay (the slide content) still get every press the overlay ignores.
    override fun sharePointerInputWithSiblings(): Boolean = true

    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) {
        if (pass != PointerEventPass.Main) return
        when (pointerEvent.type) {
            PointerEventType.Press -> onPress(pointerEvent, bounds)
            PointerEventType.Move -> onMove(pointerEvent)
            PointerEventType.Release -> onRelease(pointerEvent)
        }
    }

    private fun onPress(event: PointerEvent, bounds: IntSize) {
        if (drag != null || event.buttons.isSecondaryPressed) return
        val change = event.changes.firstOrNull() ?: return
        if (change.isConsumed) return
        val t = target() ?: return
        val size = Size(bounds.width.toFloat(), bounds.height.toFloat())
        val radius = with(currentValueOf(LocalDensity)) { MOTION_PATH_HIT_RADIUS.toPx() }
        val hit = hitTestMotionPath(t, size, change.position, radius) ?: return
        change.consume()
        drag = Drag(change.id, t, hit, change.position, size)
    }

    private fun onMove(event: PointerEvent) {
        val d = drag ?: return
        val change = event.changes.firstOrNull { it.id == d.pointer } ?: return
        change.consume()
        if (d.abandoned) return
        val delta = change.position - d.pressedAt
        if (!d.started) {
            val slop = with(currentValueOf(LocalDensity)) { DRAG_START_DISTANCE.toPx() }
            if (delta.getDistance() < slop) return
            if (!actions.begin()) {
                d.abandoned = true
                return
            }
            d.started = true
        } else if (!actions.isActive()) {
            // Esc cancelled the gesture: the rest of this drag does nothing.
            d.abandoned = true
            invalidateDraw()
            return
        }
        val screen = MotionPathScreen(d.target, d.size)
        val step = screen.toPathDelta(delta)
        val to = MotionPath.Point(d.hit.point.x + step.x, d.hit.point.y + step.y)
        actions.drag(d.target, d.hit, to, keepOnTangent = event.keyboardModifiers.isShiftPressed)
        invalidateDraw()
    }

    private fun onRelease(event: PointerEvent) {
        val d = drag ?: return
        event.changes.firstOrNull { it.id == d.pointer }?.consume()
        finish()
    }

    private fun finish() {
        val d = drag ?: return
        drag = null
        if (d.started && !d.abandoned && actions.isActive()) actions.end()
        invalidateDraw()
    }

    override fun onCancelPointerInput() = finish()

    override fun onDetach() = finish()

    private companion object {
        /** How far the pointer moves before a press on a handle becomes a drag (a click edits nothing). */
        val DRAG_START_DISTANCE = 3.dp
    }
}

/** Draws [target]: the dashed path, the start dot, curve arms, controls (circles) and anchors (squares). */
private fun DrawScope.drawMotionPath(target: MotionPathEditTarget, color: Color, highlighted: MotionPathHit?) {
    val screen = MotionPathScreen(target, size)
    val dash = PathEffect.dashPathEffect(floatArrayOf(10.dp.toPx(), 7.dp.toPx()), 0f)
    val stroke = Stroke(width = 2.dp.toPx(), pathEffect = dash)
    val start = screen.toScreen(MotionPath.Point(0.0, 0.0))
    val line = Path().apply { moveTo(start.x, start.y) }
    val path = target.path
    if (path == null) {
        val end = screen.toScreen(target.straightEnd ?: return)
        line.lineTo(end.x, end.y)
        drawPath(line, color, style = stroke)
        drawCircle(color, radius = 4.dp.toPx(), center = end)
    } else {
        for (seg in path.segments) {
            when (seg) {
                is Segment.Move -> screen.toScreen(seg.end).let { line.moveTo(it.x, it.y) }
                // Arcs draw as straight lines, as they count for direction of travel.
                is Segment.Line, is Segment.Arc -> screen.toScreen(seg.end).let { line.lineTo(it.x, it.y) }
                is Segment.Quad -> {
                    val c = screen.toScreen(seg.c)
                    val e = screen.toScreen(seg.end)
                    line.quadraticTo(c.x, c.y, e.x, e.y)
                }
                is Segment.Cubic -> {
                    val c1 = screen.toScreen(seg.c1)
                    val c2 = screen.toScreen(seg.c2)
                    val e = screen.toScreen(seg.end)
                    line.cubicTo(c1.x, c1.y, c2.x, c2.y, e.x, e.y)
                }
            }
        }
        drawPath(line, color, style = stroke)
        if (target.editable) drawArms(path, screen, color)
    }
    drawCircle(color, radius = 4.dp.toPx(), center = start)
    if (!target.editable) return
    for (h in motionPathHandles(target)) {
        val c = screen.toScreen(h.point)
        val grow = if (h == highlighted) 1.25f else 1f
        when (h.kind) {
            MotionPathHit.Kind.Anchor -> {
                val half = 5.dp.toPx() * grow
                val corner = CornerRadius(2.dp.toPx())
                drawRoundRect(color, Offset(c.x - half, c.y - half), Size(half * 2, half * 2), corner)
                drawRoundRect(Color.White, Offset(c.x - half, c.y - half), Size(half * 2, half * 2), corner, style = Stroke(1.5.dp.toPx()))
            }
            MotionPathHit.Kind.Control, MotionPathHit.Kind.Bend -> {
                val r = 4.5.dp.toPx() * grow
                drawCircle(Color.White, radius = r, center = c)
                drawCircle(color, radius = r, center = c, style = Stroke(1.5.dp.toPx()))
            }
        }
    }
}

/** Thin lines from each curve control to the anchor it belongs to. */
private fun DrawScope.drawArms(path: MotionPath, screen: MotionPathScreen, color: Color) {
    val arm = color.copy(alpha = 0.6f)
    val width = 1.dp.toPx()
    for ((si, seg) in path.segments.withIndex()) {
        val from = screen.toScreen(MotionPathEditing.startOf(path, si))
        val to = screen.toScreen(seg.end)
        when (seg) {
            is Segment.Quad -> {
                val c = screen.toScreen(seg.c)
                drawLine(arm, from, c, width)
                drawLine(arm, to, c, width)
            }
            is Segment.Cubic -> {
                drawLine(arm, from, screen.toScreen(seg.c1), width)
                drawLine(arm, to, screen.toScreen(seg.c2), width)
            }
            else -> Unit
        }
    }
}
