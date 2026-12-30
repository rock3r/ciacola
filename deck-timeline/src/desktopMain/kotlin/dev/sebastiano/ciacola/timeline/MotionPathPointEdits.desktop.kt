package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.Affine2D
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.MatchedPair
import dev.sebastiano.ciacola.document.MotionPath
import dev.sebastiano.ciacola.document.MotionPathEditing
import dev.sebastiano.ciacola.document.layoutFrameHeight
import dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import kotlin.math.abs

/** The path the stage editor edits: a `change` build's `path`, or one Magic Move element's own path. */
internal sealed interface MotionPathRef {
    val nodeId: String
}

/** One travelling element of the Magic Move from [fromSlideId] to [toSlideId] (keyed by its destination id). */
internal data class MagicMovePathRef(val fromSlideId: String, val toSlideId: String, override val nodeId: String) : MotionPathRef

/**
 * The Magic Move element the stage edits: the selected timeline row is a Magic Move bar of the
 * slide on stage (as its start or its end), and the stage selects nothing or only that element. A
 * `match` key can pair two ids: on the first slide the element then has the id of its start.
 */
internal fun magicMoveEditRef(
    doc: DeckDocument,
    presentedSlideId: String,
    selectedTrack: DocumentTimelineTrackRef?,
    stageSelectedNodeIds: Set<String>,
): MagicMovePathRef? {
    val bar = selectedTrack?.magicMoveElement() ?: return null
    if (presentedSlideId != bar.fromSlideId && presentedSlideId != bar.toSlideId) return null
    if (stageSelectedNodeIds.isNotEmpty()) {
        val start = if (presentedSlideId == bar.fromSlideId) MagicMovePathPresets.pair(doc, bar.fromSlideId, bar.toSlideId, bar.nodeId) else null
        if (stageSelectedNodeIds != setOf(start?.fromNodeId ?: bar.nodeId)) return null
    }
    return MagicMovePathRef(bar.fromSlideId, bar.toSlideId, bar.nodeId)
}

/**
 * The Magic Move element's own path, from its centre on the first slide, as playback draws it
 * ([normalizeMagicMovePath]). Its end stays locked: the element always lands where the next slide
 * places it, so only the points between and the curve
 * controls move. Without a `path`, the straight move shows a bend handle, as for a build.
 *
 * [stageSize] gives the measured size of the pair's element that is on stage. It stands in for both
 * ends when neither slide sets that side of the frame, and it moves the drawing only: the chord
 * stays as the frames give it, because edits store it.
 *
 * `null` when only layout knows where the element starts or ends ([MatchedPair.hasKnownPlaces]).
 */
internal fun magicMoveEditTarget(
    doc: DeckDocument,
    themeName: String?,
    ref: MagicMovePathRef,
    readOnly: Boolean,
    stageSize: (MatchedPair) -> Size? = { null },
): MotionPathEditTarget? {
    val pair = MagicMovePathPresets.pair(doc, ref.fromSlideId, ref.toSlideId, ref.nodeId)?.takeIf { it.hasKnownPlaces } ?: return null
    val fw = pair.fromNode.frame?.w ?: 0.0
    val fh = pair.fromNode.frame?.h ?: 0.0
    val tw = pair.toNode.frame?.w ?: 0.0
    val th = pair.toNode.frame?.h ?: 0.0
    val s = pair.fromAffine.mapPoint(fw / 2, fh / 2)
    val e = pair.toAffine.mapPoint(tw / 2, th / 2)
    val chord = MotionPath.Point(e.x - s.x, e.y - s.y)
    val path = MagicMoveElementEdits.effectiveTransition(doc, themeName, ref.fromSlideId)
        ?.elements?.get(ref.nodeId)?.path?.takeIf { it.isNotBlank() }?.let(MotionPath::parse)
        // The editor shows and edits the path as it plays: corrected when the destination moved.
        ?.let { normalizeMagicMovePath(it, chord) }
    if (path == null && chord.x == 0.0 && chord.y == 0.0) return null
    val open = pair.openSides(stageSize)
    val w = open.width
    val h = open.height
    return MotionPathEditTarget(
        ref = ref,
        origin = MotionPath.Point(s.x + ((w ?: fw) - fw) / 2, s.y + ((h ?: fh) - fh) / 2),
        path = path,
        straightEnd = if (path == null) chord else null,
        stageWidth = doc.stage.width.toFloat().coerceAtLeast(1f),
        stageHeight = doc.stage.height.toFloat().coerceAtLeast(1f),
        editable = !readOnly,
        endLocked = true,
        passThrough = listOf(
            PathRect.centred(MotionPath.Point(0.0, 0.0), w ?: fw, h ?: fh),
            PathRect.centred(chord, w ?: tw, h ?: th),
        ),
    )
}

/** The measured [width] and [height] of a pair's element, each `null` where the frames give that side. */
internal class OpenSides(val width: Double?, val height: Double?)

/** The sides that neither slide of this pair sets, from the size [stageSize] measured. */
internal fun MatchedPair.openSides(stageSize: (MatchedPair) -> Size?): OpenSides {
    // The measured size leaves out a turn or a scale, so it only fits an element without either.
    val upright = fromAffine.isTranslation && toAffine.isTranslation
    val openWidth = upright && fromNode.frame?.w == null && toNode.frame?.w == null
    val openHeight = upright && fromNode.layoutFrameHeight == null && toNode.layoutFrameHeight == null &&
        (fromNode.frame?.h ?: 0.0) == (toNode.frame?.h ?: 0.0)
    val measured = if (openWidth || openHeight) stageSize(this) else null
    return OpenSides(measured?.width?.toDouble()?.takeIf { openWidth }, measured?.height?.toDouble()?.takeIf { openHeight })
}

private val Affine2D.isTranslation: Boolean get() = a == 1.0 && b == 0.0 && c == 0.0 && d == 1.0

/**
 * The path the stage editor shows right now, for the elements selected on the stage. Only drawing and
 * hit testing need [measuredSize]; edits do not depend on where the path is drawn.
 */
internal fun DocumentTimelineController.motionPathEditTargetFor(
    stageSelectedNodeIds: Set<String>,
    measuredSize: (nodeId: String) -> Size? = { null },
): MotionPathEditTarget? =
    motionPathEditTarget(
        doc = store.document,
        presentedSlideId = currentPresentedSlideId,
        selectedTrack = selectedTrackRef(),
        stageSelectedNodeIds = stageSelectedNodeIds,
        readOnly = store.isReadOnly,
        severalTimelineRows = hasMultiRowSelection,
        themeName = activeThemeName,
        measuredSize = measuredSize,
    )

/**
 * Applies [transform] to the path of [ref], as one undo step or inside the active gesture. The
 * selected point stays valid only for the path this edit writes: see [MotionPathPointSelection].
 */
internal fun DocumentTimelineController.editMotionPathRef(
    ref: MotionPathRef,
    label: String,
    useActiveGesture: Boolean = false,
    mergeKey: Any? = null,
    transform: (MotionPath) -> MotionPath?,
): Boolean {
    var written: String? = null
    val recorded: (MotionPath) -> MotionPath? = { path -> transform(path)?.also { written = it.toSvg() } }
    val ok = applyMotionPathEdit(ref, label, useActiveGesture, mergeKey, recorded)
    val path = written ?: return false
    if (ok) {
        motionPathPoints.pathSvg = path
        // A gesture commits later; the editor records that revision when it ends the gesture.
        if (!useActiveGesture) motionPathPoints.revision = store.revision
    }
    return ok
}

private fun DocumentTimelineController.applyMotionPathEdit(
    ref: MotionPathRef,
    label: String,
    useActiveGesture: Boolean,
    mergeKey: Any?,
    transform: (MotionPath) -> MotionPath?,
): Boolean = applyDocumentMutation(label, useActiveGesture, mergeKey) { doc ->
    when (ref) {
        is MotionPathBuildRef -> DocumentTimelineMotionPathEdits.editPath(doc, ref.slideId, ref.nodeId, ref.buildIndex, transform)
        is MagicMovePathRef -> {
            val target = magicMoveEditTarget(doc, activeThemeName, ref, readOnly = false) ?: return@applyDocumentMutation doc
            val chord = target.straightEnd ?: target.path?.end ?: return@applyDocumentMutation doc
            MagicMoveElementEdits.editPathDoc(doc, activeThemeName, ref, chord, transform)
        }
    }
}

// ── Point selection ─────────────────────────────────────────────────────────────────────────────

/** A selected motion path point: an anchor or a curve control of one path. */
internal data class SelectedPathPoint(val ref: MotionPathRef, val handleIndex: Int, val kind: MotionPathHit.Kind)

/**
 * The motion path point selected on the stage. It is kept by path, so it only counts while the
 * stage shows that path, and it never outlives a change of selection.
 *
 * A handle index means something only for one version of the path, so the selection also keeps
 * that version: the path ([pathSvg]) and the deck [revision] when the point was selected, both
 * updated by each edit the editor makes itself. When the deck changes any other way (undo, redo,
 * the inspector, a file reload), the index could name another point, so the selection is dropped.
 * The revision catches a redo that brings back the very path the point was selected on.
 *
 * Both are snapshot state, like [point]: the Edit menu and the key bindings read the selection in
 * composition, so they must see the editor record a new revision when its own gesture commits.
 */
@Stable
internal class MotionPathPointSelection {
    var point: SelectedPathPoint? by mutableStateOf(null)

    /** The path the selected index belongs to, as SVG path data (`null` for a straight move). */
    var pathSvg: String? by mutableStateOf(null)

    /** The store revision the selection belongs to. */
    var revision: Long by mutableLongStateOf(-1L)

    // Keyboard nudge bursts: presses closer together than NUDGE_BURST_GAP_MS join one undo step.
    var lastNudgeAtMs: Long = Long.MIN_VALUE
    var lastNudged: SelectedPathPoint? = null
    var burst: Int = 0
}

/** Nudges closer together than this are one burst, and one undo step. */
internal const val NUDGE_BURST_GAP_MS = 1_000L

private data class NudgeBurstKey(val point: SelectedPathPoint, val burst: Int)

/** The selected point of [target] as a handle it shows now, or `null`. */
internal fun DocumentTimelineController.selectedMotionPathHit(target: MotionPathEditTarget): MotionPathHit? {
    val p = motionPathPoints.point ?: return null
    if (p.ref != target.ref || !target.editable) return null
    if (target.path?.toSvg() != motionPathPoints.pathSvg) return null
    // During a drag the revision holds still until the gesture commits.
    if (store.revision != motionPathPoints.revision) return null
    return motionPathHandles(target).firstOrNull { it.kind == p.kind && it.handleIndex == p.handleIndex }
}

internal fun DocumentTimelineController.selectMotionPathPoint(target: MotionPathEditTarget, hit: MotionPathHit?) {
    motionPathPoints.pathSvg = target.path?.toSvg()
    motionPathPoints.revision = store.revision
    motionPathPoints.point = hit?.takeIf { it.kind != MotionPathHit.Kind.Bend }?.let { SelectedPathPoint(target.ref, it.handleIndex, it.kind) }
}

/**
 * Applies [edit] only to the path [target] was read from. Index-based edits (a menu item, a
 * double-click) were aimed at that version; if the path changed since, they would land on the
 * wrong point, so they change nothing.
 */
private fun guarded(target: MotionPathEditTarget, edit: (MotionPath) -> MotionPath?): (MotionPath) -> MotionPath? {
    val expected = target.path?.toSvg()
    return { current -> if (expected != null && current.toSvg() != expected) null else edit(current) }
}

/** Whether a motion path point is selected on the path the stage shows now, so the arrows and Delete act on it. */
fun DocumentTimelineController.hasSelectedMotionPathPoint(stageSelectedNodeIds: Set<String>): Boolean =
    motionPathPoints.point != null && motionPathEditTargetFor(stageSelectedNodeIds)?.let { selectedMotionPathHit(it) } != null

/** Whether any motion path point is selected (for Esc, which clears it with the rest of the selection). */
val DocumentTimelineController.hasMotionPathPointSelection: Boolean get() = motionPathPoints.point != null

/** Ends the editor's own drag gesture, keeping the point it moved selected. */
internal fun DocumentTimelineController.commitMotionPathGesture() {
    commitActiveGesture()
    motionPathPoints.revision = store.revision
}

fun DocumentTimelineController.clearMotionPathPointSelection() {
    motionPathPoints.point = null
}

// ── Point edits ─────────────────────────────────────────────────────────────────────────────────

/**
 * Adds an anchor on segment [segmentIndex] at [t] (a double-click on the path), as one undo step,
 * and selects it. A straight move gets its first `path`. The path keeps its exact shape.
 */
internal fun DocumentTimelineController.insertMotionPathPoint(target: MotionPathEditTarget, segmentIndex: Int, t: Double): Boolean {
    val shape = target.shape ?: return false
    val split = MotionPathEditing.insertPoint(shape, segmentIndex, t) ?: return false
    if (!editMotionPathRef(target.ref, "Add path point", transform = guarded(target) { MotionPathEditing.insertPoint(it, segmentIndex, t) })) return false
    motionPathPoints.point = SelectedPathPoint(target.ref, MotionPathEditing.anchorIndexOf(split, segmentIndex), MotionPathHit.Kind.Anchor)
    return true
}

/** Removes the anchor at [handleIndex] of [target], joining its two segments. The end of the move stays. */
internal fun DocumentTimelineController.removeMotionPathPoint(target: MotionPathEditTarget, handleIndex: Int): Boolean {
    val path = target.path ?: return false
    if (!MotionPathEditing.canRemovePoint(path, handleIndex)) return false
    val ok = editMotionPathRef(target.ref, "Delete path point", transform = guarded(target) { MotionPathEditing.removePoint(it, handleIndex) })
    if (ok) motionPathPoints.point = null
    return ok
}

/** Makes the anchor at [handleIndex] smooth or a corner, as one undo step, keeping it selected. */
internal fun DocumentTimelineController.setMotionPathPointType(target: MotionPathEditTarget, handleIndex: Int, smooth: Boolean): Boolean {
    val path = target.path ?: return false
    val segment = MotionPathEditing.locate(path, handleIndex)?.segmentIndex ?: return false
    val edit: (MotionPath) -> MotionPath? = {
        if (smooth) MotionPathEditing.makeSmooth(it, handleIndex) else MotionPathEditing.makeCorner(it, handleIndex)
    }
    val result = edit(path) ?: return false
    if (!editMotionPathRef(target.ref, if (smooth) "Smooth path point" else "Corner path point", transform = guarded(target, edit))) return false
    // Straight sides become curves, so the anchor's handle index can change; its segment does not.
    motionPathPoints.point = SelectedPathPoint(target.ref, MotionPathEditing.anchorIndexOf(result, segment), MotionPathHit.Kind.Anchor)
    return true
}

/**
 * Whether [deleteSelectedMotionPathPoint] would delete a point: the selected one is an anchor before the
 * end of the move. A control or the end can be selected too, but neither can go.
 */
fun DocumentTimelineController.canDeleteSelectedMotionPathPoint(stageSelectedNodeIds: Set<String>): Boolean {
    val target = motionPathEditTargetFor(stageSelectedNodeIds) ?: return false
    val hit = selectedMotionPathHit(target)?.takeIf { it.kind == MotionPathHit.Kind.Anchor } ?: return false
    return target.path?.let { MotionPathEditing.canRemovePoint(it, hit.handleIndex) } == true
}

/** Deletes the selected point (`Delete` / `Backspace`). A control, or the end of the move, stays: the key does nothing then. */
fun DocumentTimelineController.deleteSelectedMotionPathPoint(stageSelectedNodeIds: Set<String>): Boolean {
    val target = motionPathEditTargetFor(stageSelectedNodeIds) ?: return false
    val hit = selectedMotionPathHit(target)?.takeIf { it.kind == MotionPathHit.Kind.Anchor } ?: return false
    return removeMotionPathPoint(target, hit.handleIndex)
}

/**
 * Moves the selected point by ([dx], [dy]) stage units (the arrow keys). An anchor carries its
 * controls; a control keeps a smooth point smooth. Presses less than [NUDGE_BURST_GAP_MS] apart on
 * the same point join one undo step, as long as nothing else changed the deck in between.
 */
fun DocumentTimelineController.nudgeSelectedMotionPathPoint(
    stageSelectedNodeIds: Set<String>,
    dx: Double,
    dy: Double,
    nowMs: Long = System.currentTimeMillis(),
): Boolean {
    val target = motionPathEditTargetFor(stageSelectedNodeIds) ?: return false
    val hit = selectedMotionPathHit(target) ?: return false
    val point = motionPathPoints.point ?: return false
    val state = motionPathPoints
    if (state.lastNudged != point || abs(nowMs - state.lastNudgeAtMs) > NUDGE_BURST_GAP_MS) state.burst++
    state.lastNudged = point
    state.lastNudgeAtMs = nowMs
    val delta = MotionPath.Point(dx, dy)
    return editMotionPathRef(target.ref, "Nudge path point", mergeKey = NudgeBurstKey(point, state.burst), transform = guarded(target) {
        MotionPathEditing.nudge(it, hit.handleIndex, delta)
    })
}

/**
 * The point menu of the anchor at [handleIndex]: Smooth Point, Corner Point and Delete Point, with
 * PowerPoint's names. Items that would change nothing are disabled. The Delete Point hint comes
 * from the keymap.
 */
internal fun motionPathPointMenuEntries(
    controller: DocumentTimelineController,
    target: MotionPathEditTarget,
    handleIndex: Int,
): List<CiacolaContextMenuEntry> {
    val path = target.path ?: return emptyList()
    if (!target.editable) return emptyList()
    val canType = MotionPathEditing.canChangePointType(path, handleIndex)
    return listOf(
        CiacolaContextMenuEntry.Action(
            label = "Smooth Point",
            enabled = canType && !MotionPathEditing.isSmooth(path, handleIndex),
            testTag = "ciacola-motion-path-menu-smooth",
        ) { controller.setMotionPathPointType(target, handleIndex, smooth = true) },
        CiacolaContextMenuEntry.Action(
            label = "Corner Point",
            enabled = MotionPathEditing.canMakeCorner(path, handleIndex),
            testTag = "ciacola-motion-path-menu-corner",
        ) { controller.setMotionPathPointType(target, handleIndex, smooth = false) },
        CiacolaContextMenuEntry.Divider,
        CiacolaContextMenuEntry.Action(
            label = "Delete Point",
            shortcutHint = StudioKeymap.Default.shortcutText(StudioActions.DeletePathPoint),
            enabled = MotionPathEditing.canRemovePoint(path, handleIndex),
            testTag = "ciacola-motion-path-menu-delete",
        ) { controller.removeMotionPathPoint(target, handleIndex) },
    )
}

// ── Snapping ────────────────────────────────────────────────────────────────────────────────────

/** Where a dragged point lands after snapping, and the axes that snapped ([x], [y], in path units). */
internal data class MotionPathSnap(val point: MotionPath.Point, val x: Double?, val y: Double?)

/**
 * What a dragged point snaps to, in path units: the element's start and end positions, the slide
 * centre and the path's other anchors. The point's own position before the drag is left out, so it
 * can leave it.
 */
internal fun motionPathSnapTargets(target: MotionPathEditTarget, hit: MotionPathHit): List<MotionPath.Point> {
    val out = ArrayList<MotionPath.Point>()
    out += MotionPath.Point(0.0, 0.0)
    (target.path?.end ?: target.straightEnd)?.let { out += it }
    out += MotionPath.Point(target.stageWidth / 2.0 - target.origin.x, target.stageHeight / 2.0 - target.origin.y)
    target.path?.handles()?.filter { it.isAnchor }?.forEach { out += it.point }
    return out.filter { it != hit.point }.distinct()
}

/**
 * Snaps [to] on each axis to the nearest target within [threshold] (path units) on that axis. A
 * point within the threshold on both axes lands on a target; one within it on one axis lines up
 * with it.
 */
internal fun snapMotionPathPoint(to: MotionPath.Point, targets: List<MotionPath.Point>, threshold: Double): MotionPathSnap {
    val x = targets.map { it.x }.filter { abs(it - to.x) <= threshold }.minByOrNull { abs(it - to.x) }
    val y = targets.map { it.y }.filter { abs(it - to.y) <= threshold }.minByOrNull { abs(it - to.y) }
    return MotionPathSnap(MotionPath.Point(x ?: to.x, y ?: to.y), x, y)
}
