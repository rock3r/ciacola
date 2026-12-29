package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.drawn
import dev.sebastiano.ciacola.document.render.DocumentTextHeightMeasurer
import dev.sebastiano.ciacola.document.render.textAreaTop
import dev.sebastiano.ciacola.theme.LocalDeckTheme
import dev.sebastiano.ciacola.ui.inspectorAccent
import kotlin.math.roundToInt

/** Text this much taller than its frame, in document units, counts as overflow. Smaller gaps are rounding. */
internal const val TEXT_FRAME_OVERFLOW_TOLERANCE: Double = 1.0

/**
 * How much taller than [frame] the [text] is, in document units, surface padding included, when it
 * lays out at the frame's width ([textFrameSpill] says how far it then runs out of the frame). It is 0
 * when the text fits, and for frames whose height does not hold the text back: a text box (its height
 * follows its text), a text area that shrinks its text to fit, and a frame without an explicit width
 * and height (a flow child, sized by its layout).
 */
internal fun textFrameOverflow(text: TextPayload, frame: FrameSpec?, measurer: DocumentTextHeightMeasurer): Double {
    if (text.isTextBox || text.shrinksToFit) return 0.0
    val width = frame?.w ?: return 0.0
    val height = frame.h ?: return 0.0
    if (text.value.plainText.isBlank()) return 0.0
    val overflow = measurer.heightAt(text, width) - height
    return if (overflow > TEXT_FRAME_OVERFLOW_TOLERANCE) overflow else 0.0
}

/**
 * How far the stage draws [text] past the bottom edge of a frame [frameHeight] tall, when the text is
 * [overflow] taller than that frame (see [textFrameOverflow]). The text starts where [textAreaTop] puts
 * it below the top padding, so text that does not fit spills down at every vertical alignment. It can
 * run over the bottom padding first, so this can be less than [overflow].
 */
internal fun textFrameSpill(text: TextPayload, frameHeight: Double, overflow: Double): Double {
    if (overflow <= 0.0) return 0.0
    val padding = text.surface?.padding?.drawn()
    val top = padding?.top ?: 0.0
    val room = frameHeight - top - (padding?.bottom ?: 0.0)
    val textHeight = room + overflow
    val start = top + text.textAreaTop(textHeight.roundToInt(), room.roundToInt())
    return (start + textHeight - frameHeight).coerceAtLeast(0.0)
}

/** Test tag of the overflow marker under a selected text frame whose text does not fit. */
internal fun textOverflowMarkerTag(nodeId: String): String = "ciacola-stage-text-overflow-$nodeId"

private val MarkerSize = 12.dp

/** Gap between the end of the text and the marker. */
private val MarkerGap = 6.dp

/** The marker never sits closer to the frame's bottom edge than this: below the bottom resize handle's hit box. */
private val MarkerMinDrop = STAGE_HANDLE_SIZE * 2

/**
 * Where the overflow marker of a frame goes, in overlay px. [spill] is the frame's bottom edge
 * continued down its own y axis to where the text ends: bottom-left, then the two far corners, then
 * bottom-right. [markerCenter] sits further down that axis, and [angleDegrees] turns the marker with
 * the frame.
 */
internal data class TextOverflowMarkerPlacement(val spill: List<Offset>, val markerCenter: Offset, val angleDegrees: Float)

/**
 * The marker placement for a frame drawn as [frame] (overlay px, turned or level) whose text runs
 * [spillFraction] of its height past its bottom edge. The marker sits [gapPx] past the end of the
 * text, and never closer than [minDropPx] to the bottom edge, so it clears the bottom resize handle.
 * Everything follows the frame's own axes, so a turned frame, or a frame in a turned group, spills
 * the way its text does.
 */
internal fun textOverflowMarkerPlacement(
    frame: StageQuad,
    spillFraction: Float,
    gapPx: Float,
    minDropPx: Float,
    markerSizePx: Float,
): TextOverflowMarkerPlacement {
    val far = 1f + spillFraction
    val spill = listOf(frame.pointAt(0f, 1f), frame.pointAt(0f, far), frame.pointAt(1f, far), frame.pointAt(1f, 1f))
    val drop = maxOf(frame.height * spillFraction + gapPx, minDropPx) + markerSizePx / 2f
    val center = frame.pointAt(0.5f, 1f) + frame.axisY * drop
    return TextOverflowMarkerPlacement(spill, center, frame.angleDegrees.toFloat())
}

/**
 * A quiet marker for each selected text frame whose text is taller than the frame (#284). A faded,
 * dashed outline continues the frame down to where the text ends, and a small box with a plus sits
 * centred under it, as Keynote marks clipped text. Both follow the frame's own axes, so they turn
 * with a turned frame or group. The selection chrome draws it, so it shows in Edit only, never in
 * Review or Present.
 *
 * Each text is measured once per change of its node (text, style or frame), never per frame. A drag
 * moves the marker in the layout and draw phases through [frameQuad], without recomposing.
 */
@Composable
internal fun StageTextOverflowMarkers(
    selectedNodes: List<NodeSpec>,
    measurer: DocumentTextHeightMeasurer?,
    scale: Float,
    /** The frame as the node draws it, in stage units: turned when it or a group above it is turned. */
    frameQuad: (NodeSpec) -> StageQuad?,
) {
    measurer ?: return
    // Each overflowing node with how far its text runs past the frame's bottom edge, as a fraction of the
    // frame's height, so the marker also follows a scaled frame.
    val overflowing = remember(selectedNodes, measurer) {
        selectedNodes.mapNotNull { node ->
            val text = node.text ?: return@mapNotNull null
            val height = node.frame?.h ?: return@mapNotNull null
            val overflow = textFrameOverflow(text, node.frame, measurer).takeIf { it > 0.0 } ?: return@mapNotNull null
            node to (textFrameSpill(text, height, overflow) / height).toFloat()
        }
    }
    if (overflowing.isEmpty()) return
    val accent = inspectorAccent()
    val halo = selectionHaloFor(LocalDeckTheme.current.colors.background)
    for ((node, spillFraction) in overflowing) {
        fun Density.placement(): TextOverflowMarkerPlacement? {
            val quad = frameQuad(node)?.scaled(scale) ?: return null
            return textOverflowMarkerPlacement(quad, spillFraction, MarkerGap.toPx(), MarkerMinDrop.toPx(), MarkerSize.toPx())
        }
        Box(
            Modifier
                .offset {
                    val center = placement()?.markerCenter ?: return@offset IntOffset(-10_000, -10_000)
                    val half = MarkerSize.toPx() / 2f
                    IntOffset((center.x - half).roundToInt(), (center.y - half).roundToInt())
                }
                .size(MarkerSize)
                .drawBehind {
                    val placement = placement() ?: return@drawBehind
                    // This scope is the marker's box: shift the outline from overlay px into it.
                    val origin = placement.markerCenter - Offset(size.width / 2f, size.height / 2f)
                    drawSpillOutline(placement.spill.map { it - origin }, accent, halo)
                    rotate(placement.angleDegrees) { drawOverflowMarker(accent) }
                }
                .semantics { contentDescription = "Text does not fit its frame" }
                .testTag(textOverflowMarkerTag(node.id)),
        )
    }
}

/** The frame's sides continued along [spill] and its far edge, dashed and faded like the outline of a node not visible now. */
private fun DrawScope.drawSpillOutline(spill: List<Offset>, accent: Color, halo: Color) {
    val stroke = 1.5.dp.toPx()
    val dashes = PathEffect.dashPathEffect(floatArrayOf(4f * stroke, 3f * stroke))
    val haloColor = halo.copy(alpha = halo.alpha * 0.4f)
    val lineColor = accent.copy(alpha = accent.alpha * 0.55f)
    val sides = spill.zipWithNext()
    for ((from, to) in sides) drawLine(haloColor, from, to, strokeWidth = stroke * 3f)
    for ((from, to) in sides) drawLine(lineColor, from, to, strokeWidth = stroke, pathEffect = dashes)
}

/** A white face with an accent outline and plus, like the resize handles, so it reads on any slide. */
private fun DrawScope.drawOverflowMarker(accent: Color) {
    val rim = 1.dp.toPx()
    val corner = CornerRadius(2.dp.toPx())
    // jewel-exception: the marker is drawn over slide content, so it carries the same dark rim as the resize handles
    drawRoundRect(Color(0x99000000), topLeft = Offset(-rim, -rim), size = size.copy(size.width + 2 * rim, size.height + 2 * rim), cornerRadius = corner)
    drawRoundRect(Color.White, cornerRadius = corner)
    drawRoundRect(accent, cornerRadius = corner, style = Stroke(width = 1.dp.toPx()))
    val arm = size.minDimension * 0.28f
    val stroke = 1.5.dp.toPx()
    drawLine(accent, Offset(center.x - arm, center.y), Offset(center.x + arm, center.y), strokeWidth = stroke)
    drawLine(accent, Offset(center.x, center.y - arm), Offset(center.x, center.y + arm), strokeWidth = stroke)
}
