package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.Affine2D
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CrossSlideGeometry
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.explicitPosition
import dev.sebastiano.ciacola.document.layoutFrameHeight
import dev.sebastiano.ciacola.effects.v2.BuildEffects
import dev.sebastiano.ciacola.effects.v2.StageTravel
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Where the content of a container is on the slide at one moment, with all the containers around it. It
 * holds their own place, turn and scale, also while a `change` plays, but not what their build effects do.
 */
@Immutable
data class ContainerPlace(
    /** From the content of the container to the slide. */
    val toStage: Affine2D,
    /** False when only the layout knows where a container is. The turn and the scale are always right. */
    val isPlaced: Boolean,
    /** False when a container is turned or scaled at any time in this step. */
    val isPlain: Boolean,
) {
    /** The place of the content of [container], which is itself in this place. */
    internal fun inside(container: EvaluatedNodeFrame, placedByFrame: Boolean): ContainerPlace {
        val node = container.resolvedNode
        val position = node.frame.explicitPosition.takeIf { placedByFrame && container.placementBlend == null }
        val w = node.frame?.w
        val h = node.layoutFrameHeight
        val payload = node.stack ?: node.row ?: node.column
        val padding = combinePadding(payload?.padding, payload?.surface?.padding)
        val path = container.motionPathDelta
        val local = CrossSlideGeometry.nodeLocalTransform(
            node = node,
            x = (position?.x ?: 0.0) + path.x,
            y = (position?.y ?: 0.0) + path.y,
            w = w ?: 0.0,
            h = h ?: 0.0,
        )
        return ContainerPlace(
            toStage = toStage * local * Affine2D.translation(padding.left, padding.top),
            // A turn and a scale need the size, to know their middle.
            isPlaced = isPlaced && position != null && (!container.turnsOrScales || (w != null && h != null)),
            isPlain = isPlain && !container.turnsOrScales,
        )
    }

    companion object {
        /** The slide itself. */
        val Slide: ContainerPlace = ContainerPlace(Affine2D.Identity, isPlaced = true, isPlain = true)
    }
}

/** True when [node] is turned or scaled now, or at any time in the step that plays [activeBuilds]. */
internal fun isTurnedOrScaled(node: NodeSpec, activeBuilds: List<Pair<Int, Build>>): Boolean =
    node.rotation != 0.0 || (node.scale?.scaleX ?: 1.0) != 1.0 || (node.scale?.scaleY ?: 1.0) != 1.0 ||
        activeBuilds.any { (_, build) -> build is Build.Change && ("rotation" in build.set || "scale" in build.set || build.alignToPath) }

/** True for a build that takes an element over the edge of the slide. */
internal fun Build.crossesStageEdge(): Boolean =
    (this is Build.Enter && effect == BuildEffects.MOVE_IN) || (this is Build.Exit && effect == BuildEffects.MOVE_IN)

/**
 * How [node] in this place goes over the edge of the slide, or with [ofChildren] how its children do, as its
 * pieces. `null` when no container around the moving layer is turned or scaled: then the way needs no change.
 * [turnsOrScales] is about [node] itself and counts only for its children.
 */
internal fun ContainerPlace.stageTravel(
    node: NodeSpec,
    placedByFrame: Boolean,
    turnsOrScales: Boolean,
    stageSize: Size,
    ofChildren: Boolean,
): StageTravel? {
    if (isPlain && !(ofChildren && turnsOrScales)) return null
    val position = node.frame.explicitPosition.takeIf { placedByFrame }
    val x = position?.x ?: 0.0
    val y = position?.y ?: 0.0
    val w = node.frame?.w
    val h = node.frame?.h
    // The node's own turn and scale are outside of the layer of its children, like those of its containers. Its
    // own layer moves as it does without a container, from where its offset puts it.
    val local = if (ofChildren) {
        CrossSlideGeometry.nodeLocalTransform(node, x, y, w ?: 0.0, h ?: 0.0)
    } else {
        Affine2D.translation(x + (node.offset?.x ?: 0.0), y + (node.offset?.y ?: 0.0))
    }
    val layerToStage = toStage * local
    val fromStage = layerToStage.turnAndScaleInverse() ?: return null
    var left = 0.0
    var top = 0.0
    var right = w ?: 0.0
    var bottom = h ?: 0.0
    if (ofChildren) {
        // All children go the same way. So it must also be long enough for a child that is partly outside of the node.
        val stack = node.stack
        val padding = combinePadding(stack?.padding, stack?.surface?.padding)
        for (child in stack?.children.orEmpty()) {
            val at = child.frame.explicitPosition ?: continue
            val childLeft = padding.left + at.x + (child.offset?.x ?: 0.0)
            val childTop = padding.top + at.y + (child.offset?.y ?: 0.0)
            left = min(left, childLeft)
            top = min(top, childTop)
            right = max(right, childLeft + (child.frame?.w ?: 0.0))
            bottom = max(bottom, childTop + (child.layoutFrameHeight ?: 0.0))
        }
    }
    val box = mapCorners(doubleArrayOf(left, top, right, top, right, bottom, left, bottom), layerToStage).cornerBox()
    // A size that only the layout knows counts as a whole slide, as in estimateNodeBounds.
    val fillsX = (w == null && abs(layerToStage.a) > NO_SCALE) || (h == null && abs(layerToStage.c) > NO_SCALE)
    val fillsY = (w == null && abs(layerToStage.b) > NO_SCALE) || (h == null && abs(layerToStage.d) > NO_SCALE)
    val size = Size(
        width = max(box.width, if (fillsX) stageSize.width else 1f),
        height = max(box.height, if (fillsY) stageSize.height else 1f),
    )
    // Without a known place the box starts at the corner, so the way is a whole slide or more.
    val corner = if (isPlaced && position != null) box.topLeft else Offset.Zero
    return StageTravel(Rect(corner, size), fromStage)
}

/** The inverse of the turn and the scale, or `null` when the content is so small that nothing shows. */
private fun Affine2D.turnAndScaleInverse(): Affine2D? {
    val det = a * d - b * c
    if (!(abs(det) > NO_SCALE)) return null
    return Affine2D(a = d / det, b = -b / det, c = -c / det, d = a / det)
}

private const val NO_SCALE = 1e-6
