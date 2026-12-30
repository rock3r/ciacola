package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.ContextMenuState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.CrossSlideGeometry
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MotionPath
import dev.sebastiano.ciacola.document.MotionPath.Segment
import dev.sebastiano.ciacola.document.MotionPathEditing
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.layoutFrameHeight
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.theme.LocalDeckTheme
import dev.sebastiano.ciacola.ui.CiacolaContextMenuPopup

/** A rectangle in path units (stage units relative to the path's start). */
internal data class PathRect(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    operator fun contains(p: MotionPath.Point) = p.x in left..right && p.y in top..bottom

    companion object {
        /** A [w] x [h] rectangle centred on [c]. */
        fun centred(c: MotionPath.Point, w: Double, h: Double) = PathRect(c.x - w / 2, c.y - h / 2, c.x + w / 2, c.y + h / 2)
    }
}

/**
 * The motion path the stage editor shows: one `change` build of one node on the presented slide,
 * or one Magic Move element's own path. [path] is `null` for a straight move (no `path` yet), which
 * shows a straight line with one bend handle halfway along. Points are in path units: stage units
 * relative to [origin], the node's centre when the move starts.
 *
 * [endLocked] keeps the last anchor in place: a Magic Move element always lands where the next
 * slide puts it. [passThrough] are the element's start and end frames: a press on the path line
 * inside them goes to the stage, so the element and its end ghost can still be dragged there, and a
 * double-click there reaches the element.
 */
internal data class MotionPathEditTarget(
    val ref: MotionPathRef,
    val origin: MotionPath.Point,
    val path: MotionPath?,
    val straightEnd: MotionPath.Point?,
    val stageWidth: Float,
    val stageHeight: Float,
    val editable: Boolean,
    val endLocked: Boolean = false,
    val passThrough: List<PathRect> = emptyList(),
) {
    /** The path to split or measure: [path], or the straight move as a line. */
    val shape: MotionPath? get() = path ?: straightEnd?.let(::straightPath)
}

/** What a press on the motion path overlay grabbed. [point] is where the grabbed point is now. */
internal data class MotionPathHit(val kind: Kind, val handleIndex: Int, val point: MotionPath.Point) {
    enum class Kind { Anchor, Control, Bend }
}

/**
 * Picks the path the stage shows, on the presented slide:
 * - a Magic Move bar selected in the timeline, with nothing or only that element selected on the
 *   stage: the element's own Magic Move path ([magicMoveEditTarget]);
 * - one element selected on the stage: that element;
 * - nothing selected on the stage: the element of the selected timeline row;
 * - several elements selected on the stage, or several timeline rows selected: no path, so a drag
 *   can never edit one path while several things look selected.
 *
 * The build is the selected timeline row when it is that element's path or move, or else the
 * element's first `change` build with a `path`, or else its first `change` build that moves it.
 * Only top-level nodes with an explicit frame get a path (as before), and a build that neither
 * moves the node nor has a path shows nothing. Nor does a build on step 0: the slide opens with its
 * values already set, so it never moves anything.
 *
 * [measuredSize] gives the size the stage laid an element out at. It fills in a width or a height that
 * the document leaves open, as for a text box. It moves only where the path is drawn, not its points.
 */
internal fun motionPathEditTarget(
    doc: DeckDocument,
    presentedSlideId: String?,
    selectedTrack: DocumentTimelineTrackRef?,
    stageSelectedNodeIds: Set<String>,
    readOnly: Boolean,
    severalTimelineRows: Boolean = false,
    themeName: String? = null,
    measuredSize: (nodeId: String) -> Size? = { null },
): MotionPathEditTarget? {
    if (stageSelectedNodeIds.size > 1 || severalTimelineRows) return null
    val slideId = presentedSlideId ?: return null
    magicMoveEditRef(doc, slideId, selectedTrack, stageSelectedNodeIds)?.let { ref ->
        return magicMoveEditTarget(doc, themeName, ref, readOnly) { pair ->
            measuredSize(if (slideId == ref.fromSlideId) pair.fromNodeId else pair.nodeId)
        }
    }
    val slide = doc.slides.firstOrNull { it.id == slideId } ?: return null
    val track = (selectedTrack as? DocumentTimelineTrackRef.SlideBuildTrack)?.takeIf { it.slideId == slideId }
    val nodeId = stageSelectedNodeIds.firstOrNull() ?: track?.nodeId ?: return null
    val node = slide.nodes.firstOrNull { it.id == nodeId } ?: return null
    fun plays(i: Int) = (node.builds.getOrNull(i)?.beat ?: 0) > 0
    fun hasPath(i: Int) = plays(i) && DocumentTimelineMotionPathEdits.pathBuild(node, i) != null
    fun isStraight(i: Int) = plays(i) && DocumentTimelineMotionPathEdits.straightMoveEnd(node, i) != null
    val buildIndex = track?.takeIf { it.nodeId == nodeId && (hasPath(it.buildIndex) || isStraight(it.buildIndex)) }?.buildIndex
        ?: node.builds.indices.firstOrNull(::hasPath)
        ?: node.builds.indices.firstOrNull(::isStraight)
        ?: return null
    return targetFor(doc, slideId, node, buildIndex, readOnly, measuredSize)
}

private fun targetFor(
    doc: DeckDocument,
    slideId: String,
    node: NodeSpec,
    buildIndex: Int,
    readOnly: Boolean,
    measuredSize: (nodeId: String) -> Size?,
): MotionPathEditTarget? {
    val before = JsonMergePatch.resolveNodeBeforeBuild(node, buildIndex)
    val frame = before.frame ?: return null
    val x = frame.x ?: return null
    val y = frame.y ?: return null
    val path = DocumentTimelineMotionPathEdits.pathBuild(node, buildIndex)?.second
    val straight = if (path == null) DocumentTimelineMotionPathEdits.straightMoveEnd(node, buildIndex) ?: return null else null
    val measured = if (frame.w == null || before.layoutFrameHeight == null) measuredSize(node.id) else null
    val w = frame.w ?: measured?.width?.toDouble() ?: 0.0
    val h = before.layoutFrameHeight ?: measured?.height?.toDouble() ?: frame.h ?: 0.0
    val zero = MotionPath.Point(0.0, 0.0)
    // The element plays at its frame plus its offset. A turn or a scale about another point than its
    // centre moves the centre too.
    val centre = CrossSlideGeometry.nodeLocalTransform(before, x, y, w, h).mapPoint(w / 2.0, h / 2.0)
    return MotionPathEditTarget(
        ref = MotionPathBuildRef(slideId, node.id, buildIndex),
        origin = MotionPath.Point(centre.x, centre.y),
        path = path,
        straightEnd = straight,
        stageWidth = doc.stage.width.toFloat().coerceAtLeast(1f),
        stageHeight = doc.stage.height.toFloat().coerceAtLeast(1f),
        editable = !readOnly,
        passThrough = listOf(PathRect.centred(zero, w, h), PathRect.centred(path?.end ?: straight ?: zero, w, h)),
    )
}

/** Maps path points to the pixels of an overlay of [size] and back. */
internal class MotionPathScreen(target: MotionPathEditTarget, size: Size) {
    private val ox = target.origin.x
    private val oy = target.origin.y
    val scaleX = size.width / target.stageWidth
    val scaleY = size.height / target.stageHeight

    fun toScreen(p: MotionPath.Point) = Offset(((ox + p.x) * scaleX).toFloat(), ((oy + p.y) * scaleY).toFloat())

    fun toPath(o: Offset) = MotionPath.Point(o.x.toDouble() / scaleX - ox, o.y.toDouble() / scaleY - oy)

    fun toPathDelta(delta: Offset) = MotionPath.Point(delta.x.toDouble() / scaleX, delta.y.toDouble() / scaleY)
}

/**
 * The points a press can grab on [target], in hit-test priority order: anchors, controls, bend.
 * With [MotionPathEditTarget.endLocked], the last anchor is not one of them.
 */
internal fun motionPathHandles(target: MotionPathEditTarget): List<MotionPathHit> {
    val path = target.path
    if (path == null) {
        val end = target.straightEnd ?: return emptyList()
        return listOf(MotionPathHit(MotionPathHit.Kind.Bend, -1, MotionPath.Point(end.x / 2.0, end.y / 2.0)))
    }
    val anchors = ArrayList<MotionPathHit>()
    val controls = ArrayList<MotionPathHit>()
    val all = path.handles()
    val last = all.lastOrNull { it.isAnchor }?.index
    for (h in all) {
        if (h.isAnchor) {
            if (!(target.endLocked && h.index == last)) anchors += MotionPathHit(MotionPathHit.Kind.Anchor, h.index, h.point)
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

/** The point on the path line within [radiusPx] of [pos], where a double-click adds a point, or `null`. */
internal fun hitTestMotionPathLine(target: MotionPathEditTarget, size: Size, pos: Offset, radiusPx: Float): MotionPathEditing.Nearest? {
    if (!target.editable) return null
    val shape = target.shape ?: return null
    val screen = MotionPathScreen(target, size)
    val near = MotionPathEditing.nearest(shape, screen.toPath(pos)) ?: return null
    return near.takeIf { (screen.toScreen(it.point) - pos).getDistance() <= radiusPx }
}

/** What the overlay does to the document. The composable wires it to the timeline controller. */
internal interface MotionPathEditorActions {
    /** Opens one undoable gesture for a drag. `false` when the deck cannot be edited now. */
    fun begin(): Boolean

    /** Whether the drag's gesture is still open (Esc cancels it). */
    fun isActive(): Boolean

    fun drag(target: MotionPathEditTarget, hit: MotionPathHit, to: MotionPath.Point, keepOnTangent: Boolean)

    fun end()

    /** The selected point of [target], or `null`. */
    fun selected(target: MotionPathEditTarget): MotionPathHit? = null

    /** Selects [hit] (an anchor or a control), or clears the selection with `null`. */
    fun select(target: MotionPathEditTarget, hit: MotionPathHit?) = Unit

    /** Adds a point where [at] lies on the path (a double-click), as one undo step, and selects it. */
    fun insert(target: MotionPathEditTarget, at: MotionPathEditing.Nearest) = Unit

    /** Opens the point menu of the anchor [hit] at [position] (overlay pixels). */
    fun openMenu(target: MotionPathEditTarget, hit: MotionPathHit, position: Offset) = Unit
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

internal class ControllerMotionPathActions(
    private val controller: DocumentTimelineController,
    private val onOpenMenu: (MotionPathEditTarget, MotionPathHit, Offset) -> Unit = { _, _, _ -> },
) : MotionPathEditorActions {
    override fun begin(): Boolean = controller.beginGesture(MOTION_PATH_EDIT_LABEL)

    override fun isActive(): Boolean = controller.hasActiveGesture

    override fun drag(target: MotionPathEditTarget, hit: MotionPathHit, to: MotionPath.Point, keepOnTangent: Boolean) {
        // [target] is the snapshot taken when the press landed, so its path is the gesture's start.
        val start = target.path
        if (hit.kind == MotionPathHit.Kind.Bend || start == null) {
            // A bend keeps the move's start and end, which the bend never changes.
            val end = target.straightEnd ?: return
            controller.editMotionPathRef(target.ref, MOTION_PATH_EDIT_LABEL, useActiveGesture = true) {
                MotionPathEditing.bendStraight(end, to)
            }
            return
        }
        controller.editMotionPathRef(target.ref, MOTION_PATH_EDIT_LABEL, useActiveGesture = true) {
            motionPathDragResult(start, hit, to, keepOnTangent)
        }
    }

    override fun end() = controller.commitMotionPathGesture()

    override fun selected(target: MotionPathEditTarget): MotionPathHit? = controller.selectedMotionPathHit(target)

    override fun select(target: MotionPathEditTarget, hit: MotionPathHit?) = controller.selectMotionPathPoint(target, hit)

    override fun insert(target: MotionPathEditTarget, at: MotionPathEditing.Nearest) {
        controller.insertMotionPathPoint(target, at.segmentIndex, at.t)
    }

    override fun openMenu(target: MotionPathEditTarget, hit: MotionPathHit, position: Offset) {
        controller.selectMotionPathPoint(target, hit)
        onOpenMenu(target, hit, position)
    }
}

/**
 * The motion path of the selected element on the stage, with its points and curve controls, drawn
 * and hit-tested by one modifier node (no composable per handle). It reads the document only in
 * the draw and pointer passes, so a drag or a document change redraws it without recomposing the
 * stage. Presses that miss every handle pass through to the stage, so selecting and moving
 * elements works as before. Each drag is one undo step.
 *
 * A right-click on an anchor opens its point menu (Smooth Point, Corner Point, Delete Point), a
 * stock Jewel menu whose shortcut hints come from the keymap.
 */
@Composable
internal fun MotionPathStageEditor(
    controller: DocumentTimelineController,
    stageSelectedNodeIds: Set<String>,
    modifier: Modifier = Modifier,
) {
    val color = LocalDeckTheme.current.colors.motionPathPreview
    val selection = rememberUpdatedState(stageSelectedNodeIds)
    val registry = LocalStageInspectionRegistry.current
    val sizes = remember(controller, registry) { registry?.let { RestingStageSizes(controller, it) } }
    val target = remember(controller, sizes) { { controller.motionPathEditTargetFor(selection.value) { sizes?.of(it) } } }
    val menuState = remember { ContextMenuState() }
    var menuFor by remember { mutableStateOf<Pair<MotionPathEditTarget, MotionPathHit>?>(null) }
    val actions = remember(controller) {
        ControllerMotionPathActions(controller) { t, hit, at ->
            menuFor = t to hit
            menuState.status = ContextMenuState.Status.Open(Rect(at, 0f))
        }
    }
    Box(modifier.fillMaxSize()) {
        Spacer(
            Modifier
                .fillMaxSize()
                // Its own layer, so stage redraws during playback do not run this draw block.
                .graphicsLayer()
                .testTag(MOTION_PATH_OVERLAY_TAG)
                .then(MotionPathEditorElement(target, actions, color)),
        )
        CiacolaContextMenuPopup(
            entries = { menuFor?.let { (t, hit) -> motionPathPointMenuEntries(controller, t, hit.handleIndex) }.orEmpty() },
            state = menuState,
        )
    }
}

/** Test tag of the stage motion path editor. */
const val MOTION_PATH_OVERLAY_TAG = "ciacola-motion-path-overlay"

/** Handles take presses within this distance of their centre: a 24 dp target. */
internal val MOTION_PATH_HIT_RADIUS = 12.dp

/** The path line takes double-clicks within this distance of it. */
internal val MOTION_PATH_LINE_HIT_RADIUS = 6.dp

/** A dragged point snaps to a target within this distance of it. */
internal val MOTION_PATH_SNAP_DISTANCE = 6.dp
