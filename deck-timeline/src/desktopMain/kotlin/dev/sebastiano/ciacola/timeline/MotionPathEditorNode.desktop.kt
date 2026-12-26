package dev.sebastiano.ciacola.timeline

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
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.MotionPath
import dev.sebastiano.ciacola.document.MotionPath.Segment
import dev.sebastiano.ciacola.document.MotionPathEditing
import org.jetbrains.skiko.hostOs

internal data class MotionPathEditorElement(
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

/** Holding the primary modifier (`⌘` on macOS, `Ctrl` elsewhere) turns snapping off, as for element drags. */
internal fun isMotionPathSnapSuppressed(isMetaPressed: Boolean, isCtrlPressed: Boolean, isMac: Boolean = hostOs.isMacOS): Boolean =
    if (isMac) isMetaPressed else isCtrlPressed

/**
 * Draws and handles the stage motion path editor. Presses:
 * - on a handle: a click selects it, a drag moves it (one undo step);
 * - on the path line, outside the element's own frames: a double-click adds a point there; a single
 *   press is taken, so it does not clear the stage selection;
 * - with the secondary button on an anchor: opens the point menu on release;
 * - anywhere else, also on the line inside those frames: clears the selected point and goes to the stage.
 */
internal class MotionPathEditorNode(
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
        var snap: MotionPathSnap? = null
    }

    private class LinePress(val uptimeMillis: Long, val position: Offset)

    private var drag: Drag? = null
    private var menuPress: Pair<PointerId, MotionPathHit>? = null
    private var lastLinePress: LinePress? = null

    override fun ContentDrawScope.draw() {
        drawContent()
        val t = target() ?: return
        val d = drag?.takeIf { it.started && !it.abandoned }
        // The path as the drag began, faded under the live one, so the author sees what changes.
        if (d != null) drawPathLine(d.target, color.copy(alpha = GHOST_ALPHA), MotionPathScreen(d.target, size))
        d?.snap?.let { drawSnapGuides(t, it, color) }
        drawMotionPath(t, color, highlighted = d?.hit, selected = actions.selected(t))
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
        if (drag != null || menuPress != null) return
        val change = event.changes.firstOrNull() ?: return
        if (change.isConsumed) return
        val t = target() ?: return
        val size = Size(bounds.width.toFloat(), bounds.height.toFloat())
        val density = currentValueOf(LocalDensity)
        val hit = hitTestMotionPath(t, size, change.position, with(density) { MOTION_PATH_HIT_RADIUS.toPx() })
        // Touch and pen presses carry no buttons; they count as primary.
        val isMouse = change.type == PointerType.Mouse
        if (isMouse && event.buttons.isSecondaryPressed) {
            if (hit?.kind != MotionPathHit.Kind.Anchor) return
            change.consume()
            menuPress = change.id to hit
            return
        }
        if (isMouse && !event.buttons.isPrimaryPressed) return
        if (hit != null) {
            change.consume()
            lastLinePress = null
            drag = Drag(change.id, t, hit, change.position, size)
            return
        }
        val line = hitTestMotionPathLine(t, size, change.position, with(density) { MOTION_PATH_LINE_HIT_RADIUS.toPx() })
        val at = MotionPathScreen(t, size).toPath(change.position)
        // Over the element (or its end ghost) every press is the stage's: it moves the element or opens its text.
        if (line == null || t.passThrough.any { at in it }) {
            lastLinePress = null
            if (actions.selected(t) != null) {
                actions.select(t, null)
                invalidateDraw()
            }
            return
        }
        val config = currentValueOf(LocalViewConfiguration)
        val previous = lastLinePress
        val isDouble = previous != null &&
            change.uptimeMillis - previous.uptimeMillis <= config.doubleTapTimeoutMillis &&
            (change.position - previous.position).getDistance() <= config.touchSlop * 2
        if (isDouble) {
            change.consume()
            lastLinePress = null
            actions.insert(t, line)
            invalidateDraw()
            return
        }
        lastLinePress = LinePress(change.uptimeMillis, change.position)
        change.consume()
        if (actions.selected(t) != null) {
            actions.select(t, null)
            invalidateDraw()
        }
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
            if (d.hit.kind != MotionPathHit.Kind.Bend) actions.select(d.target, d.hit)
        } else if (!actions.isActive()) {
            // Esc cancelled the gesture: the rest of this drag does nothing.
            d.abandoned = true
            invalidateDraw()
            return
        }
        val screen = MotionPathScreen(d.target, d.size)
        val step = screen.toPathDelta(delta)
        val raw = MotionPath.Point(d.hit.point.x + step.x, d.hit.point.y + step.y)
        val mods = event.keyboardModifiers
        val keepOnTangent = mods.isShiftPressed
        // Shift already pins a control to its tangent; snapping would pull it off that line.
        val snapping = !isMotionPathSnapSuppressed(mods.isMetaPressed, mods.isCtrlPressed) && !(keepOnTangent && d.hit.kind == MotionPathHit.Kind.Control)
        d.snap = if (snapping) {
            val threshold = with(currentValueOf(LocalDensity)) { MOTION_PATH_SNAP_DISTANCE.toPx() }.toDouble() / screen.scaleX
            snapMotionPathPoint(raw, motionPathSnapTargets(d.target, d.hit), threshold)
        } else {
            null
        }
        actions.drag(d.target, d.hit, d.snap?.point ?: raw, keepOnTangent)
        invalidateDraw()
    }

    private fun onRelease(event: PointerEvent) {
        menuPress?.let { (pointer, hit) ->
            val change = event.changes.firstOrNull { it.id == pointer }
            change?.consume()
            menuPress = null
            val t = target() ?: return
            if (change != null) actions.openMenu(t, hit, change.position)
            invalidateDraw()
            return
        }
        val d = drag ?: return
        event.changes.firstOrNull { it.id == d.pointer }?.consume()
        // A click (no drag) on a point selects it; a drag selected it when it started.
        if (!d.started && d.hit.kind != MotionPathHit.Kind.Bend) actions.select(d.target, d.hit)
        finish()
    }

    private fun finish() {
        menuPress = null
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

        /** The opacity of the path as the drag began. */
        const val GHOST_ALPHA = 0.35f
    }
}

/** The dashed line of [target]'s path (or straight move), from its start. */
private fun DrawScope.drawPathLine(target: MotionPathEditTarget, color: Color, screen: MotionPathScreen) {
    val dash = PathEffect.dashPathEffect(floatArrayOf(10.dp.toPx(), 7.dp.toPx()), 0f)
    val stroke = Stroke(width = 2.dp.toPx(), pathEffect = dash)
    val start = screen.toScreen(MotionPath.Point(0.0, 0.0))
    val line = Path().apply { moveTo(start.x, start.y) }
    val path = target.path
    if (path == null) {
        val end = screen.toScreen(target.straightEnd ?: return)
        line.lineTo(end.x, end.y)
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
    }
    drawPath(line, color, style = stroke)
}

/**
 * Draws [target]: the dashed path, the start dot, curve arms, controls (circles) and anchors
 * (squares). The [selected] point draws larger, filled white with a coloured outline, so the
 * selection never depends on colour alone.
 */
private fun DrawScope.drawMotionPath(target: MotionPathEditTarget, color: Color, highlighted: MotionPathHit?, selected: MotionPathHit?) {
    val screen = MotionPathScreen(target, size)
    drawPathLine(target, color, screen)
    val path = target.path
    if (path == null) {
        target.straightEnd?.let { drawCircle(color, radius = 4.dp.toPx(), center = screen.toScreen(it)) }
    } else {
        if (target.editable) drawArms(path, screen, color)
        // A locked end is where the element lands: a dot, like the start.
        if (target.endLocked) drawCircle(color, radius = 4.dp.toPx(), center = screen.toScreen(path.end))
    }
    drawCircle(color, radius = 4.dp.toPx(), center = screen.toScreen(MotionPath.Point(0.0, 0.0)))
    if (!target.editable) return
    for (h in motionPathHandles(target)) {
        val c = screen.toScreen(h.point)
        val isSelected = selected != null && h.kind == selected.kind && h.handleIndex == selected.handleIndex
        val grow = if (h == highlighted || isSelected) 1.3f else 1f
        val fill = if (isSelected) Color.White else color
        val outline = if (isSelected) color else Color.White
        when (h.kind) {
            MotionPathHit.Kind.Anchor -> {
                val half = 5.dp.toPx() * grow
                val corner = CornerRadius(2.dp.toPx())
                drawRoundRect(fill, Offset(c.x - half, c.y - half), Size(half * 2, half * 2), corner)
                drawRoundRect(outline, Offset(c.x - half, c.y - half), Size(half * 2, half * 2), corner, style = Stroke(1.5.dp.toPx() * grow))
            }
            MotionPathHit.Kind.Control, MotionPathHit.Kind.Bend -> {
                val r = 4.5.dp.toPx() * grow
                drawCircle(if (isSelected) color else Color.White, radius = r, center = c)
                drawCircle(if (isSelected) Color.White else color, radius = r, center = c, style = Stroke(1.5.dp.toPx()))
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

/** Full-width and full-height lines through the snapped axes, and a ring on the target it snapped to. */
private fun DrawScope.drawSnapGuides(target: MotionPathEditTarget, snap: MotionPathSnap, color: Color) {
    val screen = MotionPathScreen(target, size)
    val at = screen.toScreen(snap.point)
    val width = 1.dp.toPx()
    val guide = color.copy(alpha = 0.8f)
    if (snap.x != null) drawLine(guide, Offset(at.x, 0f), Offset(at.x, size.height), width)
    if (snap.y != null) drawLine(guide, Offset(0f, at.y), Offset(size.width, at.y), width)
    if (snap.x != null && snap.y != null) drawCircle(guide, radius = 9.dp.toPx(), center = at, style = Stroke(width * 1.5f))
}
