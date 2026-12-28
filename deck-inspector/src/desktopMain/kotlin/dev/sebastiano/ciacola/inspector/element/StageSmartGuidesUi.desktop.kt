package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.autofitFrameHeight
import dev.sebastiano.ciacola.document.render.DocumentTextBaselineMeasurer
import dev.sebastiano.ciacola.document.render.DocumentTextBaselines
import dev.sebastiano.ciacola.document.render.DocumentTextHeightMeasurer
import dev.sebastiano.ciacola.document.render.textAreaTop
import dev.sebastiano.ciacola.document.render.textAreaVerticalAlignment
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.theme.colorPalette
import org.jetbrains.jewel.ui.typography

/**
 * Smart guides for the current move or resize gesture in Edit mode. The stage overlay owns one instance, builds the
 * snap space when a gesture starts, and draws [guides]. Present mode and export never compose the overlay, so guides
 * never reach the audience.
 */
@Stable
internal class StageSmartGuidesState {
    var guides: SmartGuides by mutableStateOf(SmartGuides.None)

    /** Builds the snap space for a gesture that moves or, when `resizing`, resizes `movingIds` (and their descendants). */
    var spaceProvider: (movingIds: Set<String>, resizing: Boolean) -> SmartGuideSpace = { _, _ -> SmartGuideSpace(emptyList(), 1920f, 1080f) }

    fun moveSpace(movingIds: Set<String>): SmartGuideSpace = spaceProvider(movingIds, false)

    fun resizeSpace(resizedIds: Set<String>): SmartGuideSpace = spaceProvider(resizedIds, true)

    /** Baselines of a single moving text node, or `null` for anything that is not text. */
    var baselinesProvider: (nodeId: String) -> BaselineOffsets? = { null }

    fun clear() {
        guides = SmartGuides.None
    }
}

internal val LocalStageSmartGuides = compositionLocalOf<StageSmartGuidesState?> { null }

/** Holding the primary modifier (`⌘` on macOS, `Ctrl` elsewhere) while dragging turns snapping off, like Keynote. */
internal fun isSmartGuideSnapSuppressed(mods: PointerKeyboardModifiers): Boolean =
    DocumentElementArrangeOps.isPrimaryCommandDown(mods.isCtrlPressed, mods.isMetaPressed)

/**
 * The snap space for a gesture on [movingIds]: every node of [nodes] (present at the current build) that is visible,
 * is not moving and does not sit inside a moving node. A connector and a mark have no box of their own, and follow
 * what they are attached to, so they are left out. With [resizing], so are the places and sizes that the resize itself
 * changes in rows and columns (see [resizeReflow]), because the bounds here are the ones before the gesture. A child
 * that its row or column keeps centred only matches sizes: its dragged edge ends short of the pointer.
 *
 * Bounds come from [nodeRect], the selection outline's bounds (where each node draws). Text baselines are measured on
 * [layoutRect], the node's untransformed frame.
 */
internal fun buildStageSmartGuideSpace(
    controller: DocumentElementInspectorController,
    nodes: List<NodeSpec>,
    nodeRect: (NodeSpec) -> Rect?,
    layoutRect: (NodeSpec) -> Rect? = nodeRect,
    alphaOf: (String) -> Float?,
    movingIds: Set<String>,
    stageWidth: Float,
    stageHeight: Float,
    resizing: Boolean = false,
): SmartGuideSpace {
    val slide = controller.activeSlide()
    val candidates = nodes.filter(DocumentElementArrangeOps::hasOwnBox).mapNotNull { n ->
        val bounds = nodeRect(n) ?: return@mapNotNull null
        SmartGuideCandidate(
            id = n.id,
            bounds = bounds,
            alpha = alphaOf(n.id) ?: n.opacity.toFloat(),
        )
    }
    fun candidatesIn(ids: Set<String>): Set<String> = candidates.mapNotNullTo(HashSet()) { c ->
        c.id.takeIf { DocumentElementArrangeOps.hasSelfOrAncestorIn(slide, it, ids) }
    }
    val excluded = candidatesIn(movingIds)
    val targetIds = candidates.filter { it.id !in excluded && it.alpha > 0.05f }.mapTo(HashSet()) { it.id }
    val baselines = nodes.filter { it.id in targetIds }.mapNotNull { n ->
        val bounds = nodeRect(n) ?: return@mapNotNull null
        val layout = layoutRect(n) ?: bounds
        val lines = stageTextBaselines(controller, n, layout) ?: return@mapNotNull null
        TextBaselineTarget(bounds, lines.first, lines.last)
    }
    val targets = StageSmartGuideEngine.targetsFrom(candidates, excluded)
    val handles = movingIds.singleOrNull()?.takeIf { resizing }?.let { controller.handlesWithMovingEdges(it, turned = false) }.orEmpty()
    fun targetsWithout(reflow: ResizeReflow, start: StageResizeHandle, end: StageResizeHandle) = AxisTargets(
        places = StageSmartGuideEngine.targetsFrom(candidates, excluded + reflow.grown + candidatesIn(reflow.moved)),
        sizes = StageSmartGuideEngine.targetsFrom(candidates, excluded + reflow.grown + reflow.shared),
        sizesOnly = start in handles && end in handles,
    )
    val reflow = if (resizing) controller.resizeReflow(movingIds) else null
    return SmartGuideSpace(
        targets = targets,
        stageWidth = stageWidth,
        stageHeight = stageHeight,
        baselines = baselines,
        targetsX = reflow?.let { targetsWithout(it.getValue(WeightedSide.Width), StageResizeHandle.W, StageResizeHandle.E) } ?: AxisTargets(targets),
        targetsY = reflow?.let { targetsWithout(it.getValue(WeightedSide.Height), StageResizeHandle.N, StageResizeHandle.S) } ?: AxisTargets(targets),
    )
}

/**
 * Where the baselines of text node [node], laid out at [layout], are on the stage, as stage y positions. A node
 * placed from its frame is laid out before its containers' layers, so its baselines go through them too. A turned
 * container leaves no horizontal baseline.
 */
internal fun stageTextBaselines(controller: DocumentElementInspectorController, node: NodeSpec, layout: Rect): BaselineOffsets? {
    val offsets = textBaselineOffsets(controller, node, layout) ?: return null
    val first = layout.top + offsets.first
    val last = layout.top + offsets.last
    val ops = DocumentElementArrangeOps
    val chain = controller.chromeSlide()?.let { ops.findAncestorChain(it.nodes, node.id) }?.takeIf { ops.isPlacedFromFrame(node, it) }
    val layers = chain?.let { ops.ancestorLayers(controller, it, controller.stageBoundsProvider) } ?: return BaselineOffsets(first, last)
    if (abs(layers.b) > 1e-6) return null
    fun toStage(y: Float): Float = layers.mapPoint(layout.left.toDouble(), y.toDouble()).y.toFloat()
    return BaselineOffsets(toStage(first), toStage(last))
}

/**
 * Baselines of text node [node] whose on-stage bounds are [bounds], in stage units from the top of the bounds, where
 * the stage draws them. The measurer works in the node's own frame units.
 *
 * A node with an explicit frame width has untransformed frame [bounds], so its baselines go through the same layer
 * transform the renderer applies: `scale` about the `origin` (the centre by default), then the `offset`. A rotated
 * node has no horizontal baseline. A node without a frame width has measured stage bounds, so its baselines scale by
 * the bounds-to-layout width ratio.
 */
internal fun textBaselineOffsets(controller: DocumentElementInspectorController, node: NodeSpec, bounds: Rect): BaselineOffsets? {
    val payload = node.text ?: return null
    val measurer = controller.textBaselineMeasurer ?: return null
    if (node.rotation % 360.0 != 0.0) return null
    val explicitWidth = node.frame?.w
    val frameWidth = explicitWidth ?: bounds.width.toDouble()
    if (frameWidth <= 0.0) return null
    val measured = runCatching { alignedBaselines(measurer, controller.textHeightMeasurer, node, payload, frameWidth) }.getOrNull() ?: return null
    if (explicitWidth != null) {
        return BaselineOffsets(
            first = renderedBaselineOffset(measured.first, bounds.height.toDouble(), node).toFloat(),
            last = renderedBaselineOffset(measured.last, bounds.height.toDouble(), node).toFloat(),
        )
    }
    val scale = (bounds.width / frameWidth.toFloat()).takeIf { it.isFinite() && it > 0f } ?: 1f
    return BaselineOffsets(first = measured.first.toFloat() * scale, last = measured.last.toFloat() * scale)
}

/**
 * The baselines of [payload] in the untransformed frame of [node], [frameWidth] wide, where the stage draws them: at
 * the size a text that shrinks to fit is drawn at, and moved down in a text area aligned to the middle or the bottom.
 * `null` when the fitted size or the text height is not known. A text box, or a frame without a height, needs neither.
 */
private fun alignedBaselines(
    measurer: DocumentTextBaselineMeasurer,
    heights: DocumentTextHeightMeasurer?,
    node: NodeSpec,
    payload: TextPayload,
    frameWidth: Double,
): DocumentTextBaselines? {
    val drawn = node.autofitFrameHeight?.let { measurer.fitted(payload, frameWidth, it) ?: return null } ?: payload
    val measured = measurer.baselinesAt(drawn, frameWidth) ?: return null
    val frameHeight = node.frame?.h ?: return measured
    if (drawn.textAreaVerticalAlignment() == null) return measured
    val textHeight = heights?.heightAt(drawn, frameWidth) ?: return null
    val top = drawn.textAreaTop(textHeight.roundToInt(), frameHeight.roundToInt())
    return DocumentTextBaselines(first = measured.first + top, last = measured.last + top)
}

/**
 * Where a baseline [baseline] units below the top of an untransformed frame [frameHeight] units tall lands, measured
 * from that same top, after the renderer's node layer transform: vertical scale about the origin, then the offset.
 */
internal fun renderedBaselineOffset(baseline: Double, frameHeight: Double, node: NodeSpec): Double {
    val scaleY = node.scale?.scaleY ?: 1.0
    val originY = (node.origin?.y ?: 0.5) * frameHeight
    return originY + (baseline - originY) * scaleY + (node.offset?.y ?: 0.0)
}

/** The guide colour: an orange from the Jewel palette, distinct from the blue selection accent. */
@Composable
internal fun smartGuideColor(): Color =
    JewelTheme.colorPalette.orangeOrNull(if (JewelTheme.isDark) 6 else 3) ?: JewelTheme.globalColors.outlines.warning

/**
 * Draws [guides] above the slide content: 1px lines in [guideColor] over a soft [halo] in the slide colour,
 * measured gaps with end ticks, and small Jewel labels with the gap and matched size values. [stageScale] maps stage
 * units to overlay pixels.
 */
@Composable
internal fun StageSmartGuidesLayer(guides: SmartGuides, stageScale: Float, guideColor: Color, halo: Color) {
    if (guides.isEmpty) return
    Canvas(Modifier.fillMaxSize().testTag("ciacola-doc-stage-snap-guides")) {
        val line = 1.dp.toPx().coerceAtLeast(1f)
        val tick = 3.dp.toPx()
        val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))
        for (g in guides.alignment) {
            val p = g.position * stageScale
            val a = g.spanStart * stageScale
            val b = g.spanEnd * stageScale
            val (start, end) = if (g.axis == GuideAxis.X) Offset(p, a) to Offset(p, b) else Offset(a, p) to Offset(b, p)
            val effect = if (g.kind == AlignmentGuideKind.SafeMargin) dash else null
            guideLine(start, end, guideColor, halo, line, effect)
        }
        for (s in guides.spacing) for (gap in s.gaps) measuredLine(gap.axis, gap.start, gap.end, gap.cross, stageScale, guideColor, halo, line, tick)
        for (m in guides.sizeMatches) {
            val offset = 6.dp.toPx() / stageScale
            for (r in m.rects) {
                if (m.axis == GuideAxis.X) {
                    measuredLine(GuideAxis.X, r.left, r.right, r.top - offset, stageScale, guideColor, halo, line, tick)
                } else {
                    measuredLine(GuideAxis.Y, r.top, r.bottom, r.left - offset, stageScale, guideColor, halo, line, tick)
                }
            }
        }
    }
    for (s in guides.spacing) {
        val own = s.gaps.firstOrNull() ?: continue
        val mid = (own.start + own.end) / 2f * stageScale
        val cross = own.cross * stageScale
        val at = if (own.axis == GuideAxis.X) Offset(mid, cross) else Offset(cross, mid)
        GuideValueLabel(formatHalfUnit(s.gap.toDouble()), at, guideColor, "ciacola-stage-spacing-label")
    }
    for (m in guides.sizeMatches) {
        val r = m.rects.firstOrNull() ?: continue
        val at = if (m.axis == GuideAxis.X) {
            Offset(r.center.x * stageScale, r.top * stageScale - 18f)
        } else {
            Offset(r.left * stageScale - 24f, r.center.y * stageScale)
        }
        GuideValueLabel(formatHalfUnit(m.size.toDouble()), at, guideColor, "ciacola-stage-size-match-label")
    }
}

private fun DrawScope.guideLine(from: Offset, to: Offset, color: Color, halo: Color, width: Float, effect: PathEffect? = null) {
    // Centre axis-aligned lines on a pixel so a 1px guide stays crisp instead of smearing over two pixels.
    val (start, end) = when {
        from.x == to.x -> pixelCentre(from.x, size.width).let { Offset(it, from.y) to Offset(it, to.y) }
        from.y == to.y -> pixelCentre(from.y, size.height).let { Offset(from.x, it) to Offset(to.x, it) }
        else -> from to to
    }
    drawLine(halo, start, end, strokeWidth = width * 3f)
    drawLine(color, start, end, strokeWidth = width, pathEffect = effect)
}

/** The centre of the pixel that starts at [value]. On the far [edge] of the slide it is the last pixel inside. */
private fun pixelCentre(value: Float, edge: Float): Float {
    val pixel = floor(value)
    return (if (pixel == edge) pixel - 1f else pixel) + 0.5f
}

/** A measured segment along [axis] from [from] to [to] at cross coordinate [cross] (stage units), with end ticks. */
private fun DrawScope.measuredLine(
    axis: GuideAxis,
    from: Float,
    to: Float,
    cross: Float,
    scale: Float,
    color: Color,
    halo: Color,
    width: Float,
    tick: Float,
) {
    val a = from * scale
    val b = to * scale
    val c = cross * scale
    if (axis == GuideAxis.X) {
        guideLine(Offset(a, c), Offset(b, c), color, halo, width)
        guideLine(Offset(a, c - tick), Offset(a, c + tick), color, halo, width)
        guideLine(Offset(b, c - tick), Offset(b, c + tick), color, halo, width)
    } else {
        guideLine(Offset(c, a), Offset(c, b), color, halo, width)
        guideLine(Offset(c - tick, a), Offset(c + tick, a), color, halo, width)
        guideLine(Offset(c - tick, b), Offset(c + tick, b), color, halo, width)
    }
}

/** A small Jewel-styled value label centred on [centerPx] in overlay pixels. */
@Composable
private fun GuideValueLabel(text: String, centerPx: Offset, accent: Color, tag: String) {
    val colors = JewelTheme.globalColors
    Box(
        modifier = Modifier
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                layout(placeable.width, placeable.height) {
                    placeable.place(
                        (centerPx.x - placeable.width / 2f).roundToInt(),
                        (centerPx.y - placeable.height / 2f).roundToInt(),
                    )
                }
            }
            .clip(RoundedCornerShape(3.dp))
            .background(colors.panelBackground.copy(alpha = 0.94f))
            .border(1.dp, accent, RoundedCornerShape(3.dp))
            .padding(horizontal = 4.dp, vertical = 1.dp)
            .testTag(tag),
    ) {
        Text(
            text = text,
            style = JewelTheme.typography.small.copy(fontSize = 10.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum"),
            color = colors.text.normal,
            maxLines = 1,
        )
    }
}

/** The snap correction for a resize gesture: [x] and [y] add to the raw pointer delta of the moving edges. */
internal class ResizeSnap(val x: Double, val y: Double, val suppressed: Boolean)

/**
 * Snaps the moving [edges] of [start] dragged by the raw stage delta ([dx], [dy]). Holding `⌘` / `Ctrl` turns
 * snapping off. Without a [space] (no overlay above the handles) nothing snaps.
 */
internal fun snapResizeDelta(
    space: SmartGuideSpace?,
    start: Rect,
    edges: ResizeEdges,
    dx: Double,
    dy: Double,
    viewportScale: Float,
    mods: PointerKeyboardModifiers,
): ResizeSnap {
    val suppressed = isSmartGuideSnapSuppressed(mods)
    if (space == null || suppressed) return ResizeSnap(0.0, 0.0, suppressed)
    val proposed = Rect(
        left = start.left + if (edges.left) dx.toFloat() else 0f,
        top = start.top + if (edges.top) dy.toFloat() else 0f,
        right = start.right + if (edges.right) dx.toFloat() else 0f,
        bottom = start.bottom + if (edges.bottom) dy.toFloat() else 0f,
    )
    val result = StageSmartGuideEngine.resize(space, proposed, edges, viewportScale)
    return ResizeSnap(result.delta.x.toDouble(), result.delta.y.toDouble(), suppressed = false)
}

internal fun dev.sebastiano.ciacola.document.FrameSpec.toRect(): Rect {
    val x = (x ?: 0.0).toFloat()
    val y = (y ?: 0.0).toFloat()
    return Rect(x, y, x + (w ?: 0.0).toFloat(), y + (h ?: 0.0).toFloat())
}

/** The edges a resize handle moves. A symmetric resize moves the opposite edge too, so it does not snap. */
fun resizeEdgesFor(handle: StageResizeHandle, symmetric: Boolean = false): ResizeEdges {
    val left = handle == StageResizeHandle.W || handle == StageResizeHandle.NW || handle == StageResizeHandle.SW
    val right = handle == StageResizeHandle.E || handle == StageResizeHandle.NE || handle == StageResizeHandle.SE
    val top = handle == StageResizeHandle.N || handle == StageResizeHandle.NE || handle == StageResizeHandle.NW
    val bottom = handle == StageResizeHandle.S || handle == StageResizeHandle.SE || handle == StageResizeHandle.SW
    return if (symmetric) {
        ResizeEdges(left = left || right, top = top || bottom, right = left || right, bottom = top || bottom)
    } else {
        ResizeEdges(left, top, right, bottom)
    }
}
