package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MotionPath
import dev.sebastiano.ciacola.document.MotionPathEditing
import dev.sebastiano.ciacola.document.MotionPathEnds
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PathAlignment
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorNumberField
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.CheckboxRow
import org.jetbrains.jewel.ui.component.Text

/** Motion path edits on a `change` build: align to path and moving path points. */
internal object DocumentTimelineMotionPathEdits {

    /** Each edit rounds an angle to two decimals, so angles this close are the same one. */
    private const val SAME_ANGLE = 0.011

    /** The `change` build at [buildIndex] and its parsed path, when it has one. */
    fun pathBuild(node: NodeSpec, buildIndex: Int): Pair<Build.Change, MotionPath>? {
        val build = node.builds.getOrNull(buildIndex) as? Build.Change ?: return null
        val path = build.path?.let(MotionPath::parse) ?: return null
        return build to path
    }

    /**
     * Turns align to path on (with [offsetDeg], `null` keeping the start pose) or off. On, the
     * build's end `rotation` is set to the aligned pose so the node holds it after the path. Off, that
     * rotation goes again, and the node keeps the angle it has before the build. An end rotation that
     * is not the aligned pose is the author's own, and stays.
     */
    fun setAlign(doc: DeckDocument, slideId: String, nodeId: String, buildIndex: Int, align: Boolean, offsetDeg: Double?): DeckDocument =
        updateChange(doc, slideId, nodeId, buildIndex) { node, build ->
            val path = build.path?.let(MotionPath::parse) ?: return@updateChange build
            val from = JsonMergePatch.resolveNodeBeforeBuild(node, buildIndex).rotation
            if (!align) {
                val set = if (endsAligned(build, path, from)) JsonObject(build.set - "rotation") else build.set
                return@updateChange build.copy(alignToPath = false, alignOffset = null, set = set)
            }
            val end = PathAlignment.alignedEndDeg(path, from, offsetDeg)
            build.copy(alignToPath = true, alignOffset = offsetDeg, set = build.set.with("rotation", JsonPrimitive(round2(end))))
        }

    /** Whether [build] aligns to [path] and ends in the pose that the path gives it, from [fromDeg]. */
    private fun endsAligned(build: Build.Change, path: MotionPath, fromDeg: Double): Boolean {
        if (!build.alignToPath) return false
        val end = (build.set["rotation"] as? JsonPrimitive)?.doubleOrNull ?: return false
        return abs(end - round2(PathAlignment.alignedEndDeg(path, fromDeg, build.alignOffset))) <= SAME_ANGLE
    }

    /**
     * Moves path point [handleIndex] (see [MotionPath.handles]) to [to], in path units, on its
     * own: no other point moves. Moving the last anchor also moves the build's end `frame`.
     */
    fun movePoint(doc: DeckDocument, slideId: String, nodeId: String, buildIndex: Int, handleIndex: Int, to: MotionPath.Point): DeckDocument =
        editPath(doc, slideId, nodeId, buildIndex) { it.withPoint(handleIndex, MotionPath.Point(round2(to.x), round2(to.y))) }

    /**
     * Replaces the path of the `change` build at [buildIndex] with [transform] of it. When the end
     * of the path moves, the build's end `frame` (the ghost end position) moves with it, and an
     * aligned build re-aims its end rotation. A `null` transform leaves the document as it is.
     * A straight move (a `frame` change with no `path` yet) passes [transform] the straight line
     * from the start to its end, so adding a point on it writes its first `path`.
     */
    fun editPath(
        doc: DeckDocument,
        slideId: String,
        nodeId: String,
        buildIndex: Int,
        transform: (MotionPath) -> MotionPath?,
    ): DeckDocument = updateChange(doc, slideId, nodeId, buildIndex) { node, build ->
        val path = build.path?.let(MotionPath::parse)
            ?: frameMoveEnd(node, buildIndex, build)?.let(::straightPath)
            ?: return@updateChange build
        val edited = transform(path) ?: return@updateChange build
        withPath(node, buildIndex, build, edited, syncEnd = edited.end != path.end)
    }

    /**
     * The end of a straight move: how far the `change` build at [buildIndex] moves the node's
     * `frame`, when it has no `path` yet. `null` when the build does not move the node.
     */
    fun straightMoveEnd(node: NodeSpec, buildIndex: Int): MotionPath.Point? {
        val build = node.builds.getOrNull(buildIndex) as? Build.Change ?: return null
        if (build.path != null) return null
        return frameMoveEnd(node, buildIndex, build)
    }

    /**
     * Bends the straight move of the `change` build at [buildIndex] so it passes through
     * [through] (path units) halfway along: writes a cubic `path` that keeps the same start and
     * end ([MotionPathEditing.bendStraight]). Called again in the same drag, it reshapes the bend.
     */
    fun bendStraightMove(doc: DeckDocument, slideId: String, nodeId: String, buildIndex: Int, through: MotionPath.Point): DeckDocument =
        updateChange(doc, slideId, nodeId, buildIndex) { node, build ->
            val end = frameMoveEnd(node, buildIndex, build) ?: return@updateChange build
            withPath(node, buildIndex, build, MotionPathEditing.bendStraight(end, through), syncEnd = false)
        }

    private fun frameMoveEnd(node: NodeSpec, buildIndex: Int, build: Build.Change): MotionPath.Point? {
        val frame = build.set["frame"] as? JsonObject ?: return null
        val x = (frame["x"] as? JsonPrimitive)?.doubleOrNull
        val y = (frame["y"] as? JsonPrimitive)?.doubleOrNull
        if (x == null && y == null) return null
        val before = JsonMergePatch.resolveNodeBeforeBuild(node, buildIndex).frame ?: return null
        val dx = if (x == null) 0.0 else x - (before.x ?: return null)
        val dy = if (y == null) 0.0 else y - (before.y ?: return null)
        return if (dx == 0.0 && dy == 0.0) null else MotionPath.Point(dx, dy)
    }

    private fun withPath(node: NodeSpec, buildIndex: Int, build: Build.Change, path: MotionPath, syncEnd: Boolean): Build.Change {
        var set = build.set
        if (syncEnd) {
            val before = JsonMergePatch.resolveNodeBeforeBuild(node, buildIndex).frame
            val frame = (set["frame"] as? JsonObject).orEmpty()
            set = set.with(
                "frame",
                JsonObject(
                    frame + mapOf(
                        "x" to JsonPrimitive(round2((before?.x ?: 0.0) + path.end.x)),
                        "y" to JsonPrimitive(round2((before?.y ?: 0.0) + path.end.y)),
                    ),
                ),
            )
        }
        if (build.alignToPath) {
            val from = JsonMergePatch.resolveNodeBeforeBuild(node, buildIndex).rotation
            set = set.with("rotation", JsonPrimitive(round2(PathAlignment.alignedEndDeg(path, from, build.alignOffset))))
        }
        return build.copy(path = path.toSvg(), set = set)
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
        // A later path of the same element starts where this build ends.
        MotionPathEnds.follow(node, node.copy(builds = builds))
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

/** A straight move from the start to [end], as path data (`M 0 0 L end`). */
internal fun straightPath(end: MotionPath.Point): MotionPath =
    MotionPath.of(listOf(MotionPath.Segment.Move(MotionPath.Point(0.0, 0.0)), MotionPath.Segment.Line(end)))

/** The `change` build whose motion path the stage editor shows. */
internal data class MotionPathBuildRef(val slideId: String, override val nodeId: String, val buildIndex: Int) : MotionPathRef

/** Applies [transform] to the path of [ref]'s build, as one undo step or inside the active gesture. */
internal fun DocumentTimelineController.editMotionPath(
    ref: MotionPathBuildRef,
    label: String,
    useActiveGesture: Boolean = false,
    transform: (MotionPath) -> MotionPath?,
): Boolean = applyDocumentMutation(label, useActiveGesture) { doc ->
    DocumentTimelineMotionPathEdits.editPath(doc, ref.slideId, ref.nodeId, ref.buildIndex, transform)
}

/** Bends [ref]'s straight move through [through] (path units), inside the active gesture by default. */
internal fun DocumentTimelineController.bendStraightMove(
    ref: MotionPathBuildRef,
    through: MotionPath.Point,
    useActiveGesture: Boolean = true,
): Boolean = applyDocumentMutation(MOTION_PATH_EDIT_LABEL, useActiveGesture) { doc ->
    DocumentTimelineMotionPathEdits.bendStraightMove(doc, ref.slideId, ref.nodeId, ref.buildIndex, through)
}

/** The undo label of every drag on the motion path handles. */
internal const val MOTION_PATH_EDIT_LABEL = "Edit motion path"

/**
 * Whether the stage shows the path points of [ref]'s build while its bar is selected. It shows none for an
 * element in a container or without a place of its own, and none for a build on step 0 ([motionPathEditTarget]).
 */
internal fun stageShowsPathPoints(doc: DeckDocument, ref: DocumentTimelineTrackRef.SlideBuildTrack): Boolean {
    val target = motionPathEditTarget(doc, ref.slideId, ref, setOf(ref.nodeId), readOnly = false) ?: return false
    return target.ref == MotionPathBuildRef(ref.slideId, ref.nodeId, ref.buildIndex)
}

/** `Path` section of the Animate inspector for a `change` build with a motion path. */
@Composable
internal fun BuildPathInspectorSection(
    controller: DocumentTimelineController,
    ref: DocumentTimelineTrackRef.SlideBuildTrack,
) {
    // The node without its builds' delays, so a bar drag recomposes nothing here.
    val node = rememberInspectedNode(controller, ref.slideId, ref.nodeId) ?: return
    val (build, _) = DocumentTimelineMotionPathEdits.pathBuild(node, ref.buildIndex) ?: return
    val readOnly = controller.store.isReadOnly
    val edited = controller.editedTimings.of(ref)
    val pointsOnStage by remember(controller, ref) { derivedStateOf { stageShowsPathPoints(controller.store.document, ref) } }
    InspectorSection(title = "Path", testTag = "ciacola-animate-section-track-path") {
        CheckboxRow(
            text = "Align to path",
            checked = build.alignToPath,
            onCheckedChange = { on -> controller.setPathAlign(ref, on, build.alignOffset) },
            enabled = !readOnly,
            textStyle = studioLabelStyle(),
            modifier = Modifier.testTag("ciacola-track-path-align"),
        )
        if (build.alignToPath) {
            val faces = build.alignOffset != null
            CheckboxRow(
                text = "Face along the path",
                checked = faces,
                onCheckedChange = { on -> controller.setPathAlign(ref, true, if (on) 0.0 else null) },
                enabled = !readOnly,
                textStyle = studioLabelStyle(),
                modifier = Modifier.testTag("ciacola-track-path-face"),
            )
            if (faces) {
                InspectorNumberField(
                    label = "Offset",
                    value = (build.alignOffset ?: 0.0).roundToInt(),
                    onValueChange = { v, g -> controller.editTiming(edited) { controller.setPathAlign(it, true, v.toDouble(), useActiveGesture = g) } },
                    tag = "track-path-offset",
                    editTarget = edited,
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
        if (pointsOnStage) {
            Text(
                text = "Drag the points on stage to reshape the path; the last one is where the move ends.",
                style = studioCaptionStyle(),
                color = JewelTheme.globalColors.text.normal.copy(alpha = 0.78f),
            )
        }
    }
}
