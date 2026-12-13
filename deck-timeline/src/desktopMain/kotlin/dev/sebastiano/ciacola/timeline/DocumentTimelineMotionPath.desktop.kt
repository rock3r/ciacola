package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MotionPath
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PathAlignment
import dev.sebastiano.ciacola.theme.LocalDeckTheme
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorNumberField
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.CheckboxRow
import org.jetbrains.jewel.ui.component.Text

/** Motion path edits on a `change` build: align to path and moving path points. */
internal object DocumentTimelineMotionPathEdits {

    /** The `change` build at [buildIndex] and its parsed path, when it has one. */
    fun pathBuild(node: NodeSpec, buildIndex: Int): Pair<Build.Change, MotionPath>? {
        val build = node.builds.getOrNull(buildIndex) as? Build.Change ?: return null
        val path = build.path?.let(MotionPath::parse) ?: return null
        return build to path
    }

    /**
     * Turns align to path on (with [offsetDeg], `null` keeping the start pose) or off. On, the
     * build's end `rotation` is set to the aligned pose so the node holds it after the path.
     */
    fun setAlign(doc: DeckDocument, slideId: String, nodeId: String, buildIndex: Int, align: Boolean, offsetDeg: Double?): DeckDocument =
        updateChange(doc, slideId, nodeId, buildIndex) { node, build ->
            val path = build.path?.let(MotionPath::parse) ?: return@updateChange build
            if (!align) return@updateChange build.copy(alignToPath = false, alignOffset = null)
            val from = JsonMergePatch.resolveNodeBeforeBuild(node, buildIndex).rotation
            val end = PathAlignment.alignedEndDeg(path, from, offsetDeg)
            build.copy(alignToPath = true, alignOffset = offsetDeg, set = build.set.with("rotation", JsonPrimitive(round2(end))))
        }

    /**
     * Moves path point [handleIndex] (see [MotionPath.handles]) to [to], in path units. Moving the
     * last anchor also moves the build's end `frame` (the ghost end position) and, when aligned,
     * re-aims the end rotation.
     */
    fun movePoint(doc: DeckDocument, slideId: String, nodeId: String, buildIndex: Int, handleIndex: Int, to: MotionPath.Point): DeckDocument =
        updateChange(doc, slideId, nodeId, buildIndex) { node, build ->
            val path = build.path?.let(MotionPath::parse) ?: return@updateChange build
            val point = MotionPath.Point(round2(to.x), round2(to.y))
            val moved = path.withPoint(handleIndex, point)
            var set = build.set
            val isEnd = path.handles().lastOrNull()?.index == handleIndex
            if (isEnd) {
                val before = JsonMergePatch.resolveNodeBeforeBuild(node, buildIndex).frame
                val frame = (set["frame"] as? JsonObject).orEmpty()
                set = set.with(
                    "frame",
                    JsonObject(
                        frame + mapOf(
                            "x" to JsonPrimitive(round2((before?.x ?: 0.0) + moved.end.x)),
                            "y" to JsonPrimitive(round2((before?.y ?: 0.0) + moved.end.y)),
                        ),
                    ),
                )
            }
            if (build.alignToPath) {
                val from = JsonMergePatch.resolveNodeBeforeBuild(node, buildIndex).rotation
                set = set.with("rotation", JsonPrimitive(round2(PathAlignment.alignedEndDeg(moved, from, build.alignOffset))))
            }
            build.copy(path = moved.toSvg(), set = set)
        }

    private fun JsonObject.with(key: String, value: JsonElement): JsonObject = JsonObject(this + (key to value))

    private fun JsonObject?.orEmpty(): JsonObject = this ?: JsonObject(emptyMap())

    private fun round2(v: Double): Double = (v * 100.0).roundToInt() / 100.0

    private fun updateChange(
        doc: DeckDocument,
        slideId: String,
        nodeId: String,
        buildIndex: Int,
        transform: (NodeSpec, Build.Change) -> Build.Change,
    ): DeckDocument = DocumentTimelineMutationSupport.updateNodeOnSlide(doc, slideId, nodeId) { node ->
        val build = node.builds.getOrNull(buildIndex) as? Build.Change ?: return@updateNodeOnSlide node
        val builds = node.builds.toMutableList()
        builds[buildIndex] = transform(node, build)
        node.copy(builds = builds)
    }
}

internal fun DocumentTimelineController.setPathAlign(
    ref: DocumentTimelineTrackRef.SlideBuildTrack,
    align: Boolean,
    offsetDeg: Double?,
    useActiveGesture: Boolean = false,
): Boolean = applyDocumentMutation(if (align) "Align to path" else "Stop aligning to path", useActiveGesture) { doc ->
    DocumentTimelineMotionPathEdits.setAlign(doc, ref.slideId, ref.nodeId, ref.buildIndex, align, offsetDeg)
}

internal fun DocumentTimelineController.movePathPoint(
    ref: DocumentTimelineTrackRef.SlideBuildTrack,
    handleIndex: Int,
    to: MotionPath.Point,
    useActiveGesture: Boolean = false,
): Boolean = applyDocumentMutation("Edit motion path", useActiveGesture) { doc ->
    DocumentTimelineMotionPathEdits.movePoint(doc, ref.slideId, ref.nodeId, ref.buildIndex, handleIndex, to)
}

/** `Path` section of the Animate inspector for a `change` build with a motion path. */
@Composable
internal fun BuildPathInspectorSection(
    controller: DocumentTimelineController,
    ref: DocumentTimelineTrackRef.SlideBuildTrack,
) {
    val node = DocumentTimelineMutationSupport.findNodeOnSlide(controller.store.document, ref.slideId, ref.nodeId) ?: return
    val (build, _) = DocumentTimelineMotionPathEdits.pathBuild(node, ref.buildIndex) ?: return
    val readOnly = controller.store.isReadOnly
    InspectorSection(title = "Path", testTag = "ciacola-animate-section-track-path") {
        CheckboxRow(
            text = "Align to path",
            checked = build.alignToPath,
            onCheckedChange = { on -> if (!readOnly) controller.setPathAlign(ref, on, build.alignOffset) },
            textStyle = studioLabelStyle(),
            modifier = Modifier.testTag("ciacola-track-path-align"),
        )
        if (build.alignToPath) {
            val faces = build.alignOffset != null
            CheckboxRow(
                text = "Face along the path",
                checked = faces,
                onCheckedChange = { on -> if (!readOnly) controller.setPathAlign(ref, true, if (on) 0.0 else null) },
                textStyle = studioLabelStyle(),
                modifier = Modifier.testTag("ciacola-track-path-face"),
            )
            if (faces) {
                InspectorNumberField(
                    label = "Offset",
                    value = (build.alignOffset ?: 0.0).roundToInt(),
                    onValueChange = { v, g -> controller.setPathAlign(ref, true, v.toDouble(), useActiveGesture = g) },
                    tag = "track-path-offset",
                    editTarget = ref.trackId,
                    step = 1,
                    range = -360..360,
                    suffix = "°",
                    enabled = !readOnly,
                    onBeginGesture = { controller.beginGesture("Set path angle offset") },
                    onCommitGesture = { controller.commitActiveGesture() },
                    modifier = Modifier.fillMaxWidth(),
                    textInputModifier = Modifier.studioTextInputFocus(),
                )
            }
        }
        Text(
            text = "Drag the points on stage to reshape the path; the last one is where the move ends.",
            style = studioCaptionStyle(),
            color = JewelTheme.globalColors.text.normal.copy(alpha = 0.78f),
        )
    }
}

/**
 * Draggable motion path handles over the stage for the selected `change` build with a path: the
 * path itself (dashed), anchors (squares) and curve controls (circles), at the node's centre as the
 * build starts. Only the handles take pointer input, so the rest of the stage stays clickable.
 * Nodes without an explicit root-level frame show no handles.
 */
@Composable
internal fun MotionPathStageHandles(controller: DocumentTimelineController) {
    val ref = controller.selectedTrackRef() as? DocumentTimelineTrackRef.SlideBuildTrack ?: return
    if (ref.slideId != controller.currentPresentedSlideId) return
    val doc = controller.store.document
    val slide = doc.slides.firstOrNull { it.id == ref.slideId } ?: return
    val node = slide.nodes.firstOrNull { it.id == ref.nodeId } ?: return
    val (_, path) = DocumentTimelineMotionPathEdits.pathBuild(node, ref.buildIndex) ?: return
    val before = JsonMergePatch.resolveNodeBeforeBuild(node, ref.buildIndex).frame ?: return
    val originX = (before.x ?: return) + (before.w ?: 0.0) / 2.0
    val originY = (before.y ?: return) + (before.h ?: 0.0) / 2.0
    val color = LocalDeckTheme.current.colors.motionPathPreview
    val readOnly = controller.store.isReadOnly

    val density = LocalDensity.current
    val stageWidth = doc.stage.width.toFloat().coerceAtLeast(1f)
    val stageHeight = doc.stage.height.toFloat().coerceAtLeast(1f)
    // The overlay's size, as the last layout pass measured it, for the drag gestures. The drawing and
    // the handles read their size in the draw and layout passes, so a resize does not recompose (#236).
    val overlaySize = remember { MotionPathOverlaySize() }
    fun screenFor(size: IntSize) = MotionPathScreen(density, size, stageWidth, stageHeight, originX, originY)

    Box(Modifier.fillMaxSize().onSizeChanged { overlaySize.size = it }) {
        Canvas(Modifier.fillMaxSize().testTag("ciacola-motion-path-overlay")) {
            val screen = screenFor(IntSize(size.width.roundToInt(), size.height.roundToInt()))
            val startScreen = screen.toScreen(MotionPath.Point(0.0, 0.0))
            val samples = 96
            val line = Path()
            line.moveTo(startScreen.x, startScreen.y)
            // Trace the path by its arc length so curves draw as they play.
            val pts = pathScreenPoints(path, samples, screen::toScreen)
            for (p in pts) line.lineTo(p.x, p.y)
            drawPath(line, color, style = Stroke(width = 2.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 7f), 0f)))
            for (h in path.handles()) {
                if (!h.isAnchor) {
                    // Control arms from the neighbouring anchors.
                    val anchor = path.handles().firstOrNull { it.isAnchor && it.index > h.index }?.point
                    if (anchor != null) drawLine(color.copy(alpha = 0.5f), screen.toScreen(h.point), screen.toScreen(anchor), strokeWidth = 1f)
                }
            }
            drawCircle(color, radius = 5f, center = startScreen)
        }

        for (handle in path.handles()) {
            // Keyed on the build too, so switching builds never reuses another build's handle.
            key(ref.slideId, ref.nodeId, ref.buildIndex, handle.index) {
                PathHandle(
                    handle = handle,
                    center = { size -> screenFor(size).toScreen(handle.point) },
                    currentCenter = { screenFor(overlaySize.size).toScreen(handle.point) },
                    color = color,
                    enabled = !readOnly,
                    onDragStart = { controller.beginGesture("Edit motion path") },
                    onDrag = { screen ->
                        val p = screenFor(overlaySize.size).toPath(screen)
                        controller.movePathPoint(ref, handle.index, p, useActiveGesture = true)
                    },
                    onDragEnd = { controller.commitActiveGesture() },
                )
            }
        }
    }
}

/** The overlay's last measured size. The drag gestures read it; nothing composes from it. */
private class MotionPathOverlaySize {
    var size: IntSize = IntSize.Zero
}

/**
 * Maps path points to the pixels of an overlay of [size], and back. The size goes through dp, as
 * `BoxWithConstraints` gave it, so the points land on the same pixels.
 */
private class MotionPathScreen(
    density: Density,
    size: IntSize,
    stageWidth: Float,
    stageHeight: Float,
    private val originX: Double,
    private val originY: Double,
) {
    private val scaleX = with(density) { size.width.toDp().toPx() } / stageWidth
    private val scaleY = with(density) { size.height.toDp().toPx() } / stageHeight

    fun toScreen(p: MotionPath.Point) = Offset(((originX + p.x) * scaleX).toFloat(), ((originY + p.y) * scaleY).toFloat())

    fun toPath(screen: Offset) = MotionPath.Point(screen.x / scaleX - originX, screen.y / scaleY - originY)
}

/** Screen points along [path], tracing each segment (curves sampled) for the dashed preview. */
private fun pathScreenPoints(path: MotionPath, samplesPerCurve: Int, toScreen: (MotionPath.Point) -> Offset): List<Offset> {
    val out = ArrayList<Offset>()
    var cur = MotionPath.Point(0.0, 0.0)
    for (seg in path.segments) {
        when (seg) {
            is MotionPath.Segment.Move -> cur = seg.end
            is MotionPath.Segment.Line, is MotionPath.Segment.Arc -> out += toScreen(seg.end)
            is MotionPath.Segment.Quad -> for (k in 1..samplesPerCurve) {
                val t = k.toDouble() / samplesPerCurve
                val u = 1 - t
                out += toScreen(
                    MotionPath.Point(
                        u * u * cur.x + 2 * u * t * seg.c.x + t * t * seg.end.x,
                        u * u * cur.y + 2 * u * t * seg.c.y + t * t * seg.end.y,
                    ),
                )
            }
            is MotionPath.Segment.Cubic -> for (k in 1..samplesPerCurve) {
                val t = k.toDouble() / samplesPerCurve
                val u = 1 - t
                out += toScreen(
                    MotionPath.Point(
                        u * u * u * cur.x + 3 * u * u * t * seg.c1.x + 3 * u * t * t * seg.c2.x + t * t * t * seg.end.x,
                        u * u * u * cur.y + 3 * u * u * t * seg.c1.y + 3 * u * t * t * seg.c2.y + t * t * t * seg.end.y,
                    ),
                )
            }
        }
        cur = seg.end
    }
    return out
}

@Composable
private fun PathHandle(
    handle: MotionPath.Handle,
    center: (overlaySize: IntSize) -> Offset,
    currentCenter: () -> Offset,
    color: Color,
    enabled: Boolean,
    onDragStart: () -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: () -> Unit,
) {
    val sizeDp = 14.dp
    val half = with(LocalDensity.current) { (sizeDp / 2).toPx() }
    var dragAt by remember { mutableStateOf<Offset?>(null) }
    val latestCenter by rememberUpdatedState(currentCenter)
    // The gesture coroutine outlives recompositions: always call the current callbacks.
    val latestOnDragStart by rememberUpdatedState(onDragStart)
    val latestOnDrag by rememberUpdatedState(onDrag)
    val latestOnDragEnd by rememberUpdatedState(onDragEnd)
    val shape = if (handle.isAnchor) RoundedCornerShape(2.dp) else CircleShape
    Box(
        Modifier
            .pathHandleOffset(half) { size -> center(size) }
            .size(sizeDp)
            .background(if (handle.isAnchor) color else Color.White, shape)
            .border(1.5.dp, if (handle.isAnchor) Color.White else color, shape)
            .semantics { contentDescription = if (handle.isAnchor) "Motion path point ${handle.index}" else "Motion path curve handle ${handle.index}" }
            .testTag("ciacola-motion-path-handle-${handle.index}")
            .then(
                if (!enabled) {
                    Modifier
                } else {
                    Modifier.pointerInput(handle.index) {
                        detectDragGestures(
                            onDragStart = {
                                dragAt = latestCenter()
                                latestOnDragStart()
                            },
                            onDragEnd = {
                                dragAt = null
                                latestOnDragEnd()
                            },
                            onDragCancel = {
                                dragAt = null
                                latestOnDragEnd()
                            },
                        ) { change, amount ->
                            change.consume()
                            val next = (dragAt ?: latestCenter()) + amount
                            dragAt = next
                            latestOnDrag(next)
                        }
                    }
                },
            ),
    )
}

/**
 * Centres a handle on [center] of the overlay that holds it, in the layout pass. The overlay's size
 * is the incoming max constraint, so the handle needs no subcomposition to know it (#236).
 */
private fun Modifier.pathHandleOffset(half: Float, center: (overlaySize: IntSize) -> Offset): Modifier =
    layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) {
            val c = center(IntSize(constraints.maxWidth, constraints.maxHeight))
            placeable.placeRelativeWithLayer((c.x - half).roundToInt(), (c.y - half).roundToInt())
        }
    }
