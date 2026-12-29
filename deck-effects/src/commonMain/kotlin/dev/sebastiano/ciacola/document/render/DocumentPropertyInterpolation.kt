package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp as lerpColor
import dev.sebastiano.ciacola.document.CodePaddingBlend
import dev.sebastiano.ciacola.document.ConnectorEndsBlend
import dev.sebastiano.ciacola.document.LoupeCallout
import dev.sebastiano.ciacola.document.LoupeGlass
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.CurveEvaluator
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.GradientSpec
import dev.sebastiano.ciacola.document.GradientType
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.LineRun
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TableBlend
import dev.sebastiano.ciacola.document.TableChange
import dev.sebastiano.ciacola.document.TablePayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TrackPlan
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.document.effectiveStroke
import dev.sebastiano.ciacola.document.hasSameEndsAs
import dev.sebastiano.ciacola.document.layoutFrameHeight
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure property-interpolation helpers used by [DocumentMotionEvaluator] for intra-slide `change`
 * builds and cross-slide `magicMove` travelling nodes and descendants. With [blendTable] the table of
 * the result says how far it is between both ([TablePayload.blend]); without it, it is the one of [to].
 */
internal fun interpolateDocumentNodeProperties(
    from: NodeSpec,
    to: NodeSpec,
    t: Float,
    colorResolver: DocumentColorResolver,
    interpolateFramePosition: Boolean = true,
    blendTable: Boolean = false,
): NodeSpec {
    if (t <= 0f || t >= 1f) {
        val end = if (t <= 0f) from else to
        return when {
            t < 0f || t > 1f -> pastEnd(end, from, to, t.toDouble(), interpolateFramePosition)
            interpolateFramePosition -> end
            // A motion path moves the node, and a curve can be at 1 a little before its end.
            else -> end.copy(frame = end.frame?.let { it.copy(x = from.frame?.x ?: it.x, y = from.frame?.y ?: it.y) })
        }
    }
    val td = t.toDouble()
    val clampedT = t.coerceIn(0f, 1f)

    val frame = interpolateFrame(from.frame, to.frame, td, interpolatePosition = interpolateFramePosition)
    val offset = interpolateVec2(from.offset ?: Vec2(0.0, 0.0), to.offset ?: Vec2(0.0, 0.0), td)
        .takeIf { from.offset != null || to.offset != null }
    val opacity = lerpDouble(from.opacity, to.opacity, td)
    val rotation = lerpDouble(from.rotation, to.rotation, td)
    val scale = interpolateScale(from.scale, to.scale, td)
    val origin = interpolateVec2(from.origin ?: Vec2(0.5, 0.5), to.origin ?: Vec2(0.5, 0.5), td)
        .takeIf { from.origin != null || to.origin != null }

    val fromShape = from.shape
    val toShape = to.shape
    val shape = if (fromShape != null && toShape != null) {
        val fg = fromShape.geometry
        val tg = toShape.geometry
        val (interpGeom, interpCorner) = when {
            (fg is ShapeGeometry.Ellipse && tg is ShapeGeometry.Rect &&
                isNearSquareCircleWithExplicitFrame(from) && hasExplicitFrameExtent(to)) -> {
                val rFrom = min(from.frame!!.w!!, from.frame!!.h!!) * 0.5
                val rTo = toShape.cornerRadius ?: 0.0
                ShapeGeometry.Rect to lerpDouble(rFrom, rTo, td)
            }
            (fg is ShapeGeometry.Rect && tg is ShapeGeometry.Ellipse &&
                hasExplicitFrameExtent(from) && isNearSquareCircleWithExplicitFrame(to)) -> {
                val rFrom = fromShape.cornerRadius ?: 0.0
                val rTo = min(to.frame!!.w!!, to.frame!!.h!!) * 0.5
                ShapeGeometry.Rect to lerpDouble(rFrom, rTo, td)
            }
            else -> {
                val geom = interpolateShapeGeometryAndReference(fg, tg, null, null, clampedT).geometry
                val corner = if (fromShape.cornerRadius != null || toShape.cornerRadius != null) {
                    interpolateCornerRadius(from, to, td)
                } else {
                    null
                }
                geom to corner
            }
        }
        (if (clampedT >= 0.5f) toShape else fromShape).copy(
            geometry = interpGeom,
            fill = interpolateFill(fromShape.fill, toShape.fill, clampedT, colorResolver),
            // A line without a stroke draws the default one, so it animates from and to that stroke.
            stroke = interpolateStroke(fromShape.effectiveStroke, toShape.effectiveStroke, clampedT, colorResolver),
            cornerRadius = interpCorner,
            lineRun = interpolateLineRun(from, to, clampedT),
        )
    } else {
        if (clampedT >= 0.5f) toShape else fromShape
    }

    val fromText = from.text
    val toText = to.text
    val text = if (fromText != null && toText != null) {
        val base = if (clampedT >= 0.5f) toText else fromText
        base.copy(
            size = lerpNullableDouble(fromText.size, toText.size, td),
            color = interpolateColorString(fromText.color, toText.color, clampedT, colorResolver),
            surface = interpolateSurface(fromText.surface, toText.surface, from, to, clampedT, colorResolver),
            axes = interpolateAxes(
                a = fromText.axes,
                b = toText.axes,
                progress = td,
                implicitA = { tag -> colorResolver.implicitAxisCoordinate(fromText, tag) },
                implicitB = { tag -> colorResolver.implicitAxisCoordinate(toText, tag) },
            ),
            verticalBias = interpolateVerticalBias(fromText, toText, clampedT),
        )
    } else {
        if (clampedT >= 0.5f) toText else fromText
    }

    val fromStack = from.stack
    val toStack = to.stack
    val stack = if (fromStack != null && toStack != null) {
        val base = if (clampedT >= 0.5f) toStack else fromStack
        base.copy(
            padding = interpolateNullablePadding(fromStack.padding, toStack.padding, td),
            surface = interpolateSurface(fromStack.surface, toStack.surface, from, to, clampedT, colorResolver),
        )
    } else {
        if (clampedT >= 0.5f) toStack else fromStack
    }

    val fromRow = from.row
    val toRow = to.row
    val row = if (fromRow != null && toRow != null) {
        val base = if (clampedT >= 0.5f) toRow else fromRow
        base.copy(
            gap = lerpWithDefault(fromRow.gap, toRow.gap, 0.0, td),
            padding = interpolateNullablePadding(fromRow.padding, toRow.padding, td),
            surface = interpolateSurface(fromRow.surface, toRow.surface, from, to, clampedT, colorResolver),
        )
    } else {
        if (clampedT >= 0.5f) toRow else fromRow
    }

    val fromColumn = from.column
    val toColumn = to.column
    val column = if (fromColumn != null && toColumn != null) {
        val base = if (clampedT >= 0.5f) toColumn else fromColumn
        base.copy(
            gap = lerpWithDefault(fromColumn.gap, toColumn.gap, 0.0, td),
            padding = interpolateNullablePadding(fromColumn.padding, toColumn.padding, td),
            surface = interpolateSurface(fromColumn.surface, toColumn.surface, from, to, clampedT, colorResolver),
        )
    } else {
        if (clampedT >= 0.5f) toColumn else fromColumn
    }

    val fromCode = from.code
    val toCode = to.code
    val code = if (fromCode != null && toCode != null) {
        val base = if (clampedT >= 0.5f) toCode else fromCode
        val fromPadding = fromCode.surface?.padding
        val toPadding = toCode.surface?.padding
        // Code without a surface, or without a padding, draws that of the default card, which only the
        // renderer knows. So the renderer blends the padding, also when only one side has a surface.
        val paddingBlend = if (fromPadding == toPadding) null else CodePaddingBlend(fromPadding, toPadding, td)
        if (fromCode.surface == null || toCode.surface == null) {
            if (paddingBlend == null) base else base.copy(paddingBlend = paddingBlend)
        } else {
            base.copy(
                surface = interpolateSurface(fromCode.surface, toCode.surface, from, to, clampedT, colorResolver),
                paddingBlend = paddingBlend,
            )
        }
    } else {
        if (clampedT >= 0.5f) toCode else fromCode
    }

    val fromConnector = from.connector
    val toConnector = to.connector
    val connector = if (fromConnector != null && toConnector != null) {
        // A connector without a stroke draws the default one, so it blends from and to that stroke.
        val a = fromConnector.effectiveStroke
        val b = toConnector.effectiveStroke
        val base = if (clampedT >= 0.5f) toConnector else fromConnector
        val sameEnds = fromConnector.hasSameEndsAs(toConnector)
        if (a == b && sameEnds) base else base.copy(
            stroke = if (a == b) base.stroke else interpolateStroke(a, b, clampedT, colorResolver),
            // Only the stage knows where the elements are, so the renderer blends the ends itself.
            endsBlend = if (sameEnds) null else ConnectorEndsBlend(fromConnector, toConnector, clampedT),
        )
    } else {
        if (clampedT >= 0.5f) toConnector else fromConnector
    }

    val fromLoupe = from.loupe
    val toLoupe = to.loupe
    val loupe = if (fromLoupe != null && toLoupe != null) {
        val base = if (clampedT >= 0.5f) toLoupe else fromLoupe
        val liftToggles = (fromLoupe.lift == null) != (toLoupe.lift == null)
        base.copy(
            // zoom and size hand over between an explicit value and the lift-derived one without a
            // jump: when either side sets them, both sides are resolved first and then blended.
            // Adding or removing lift changes what zoom and size derive from (an absent lift is the
            // stock 2x, not lift 0), so that also blends the resolved values.
            zoom = lerpOverride(fromLoupe.zoom, toLoupe.zoom, fromLoupe.resolvedZoom, toLoupe.resolvedZoom, td, liftToggles),
            size = lerpOverride(fromLoupe.size, toLoupe.size, fromLoupe.resolvedSize, toLoupe.resolvedSize, td, liftToggles),
            // Every other omitted field animates from (or to) the value it renders with.
            diameter = lerpWithDefault(fromLoupe.diameter, toLoupe.diameter, LoupeCallout.DEFAULT_DIAMETER, td),
            lift = lerpWithDefault(fromLoupe.lift, toLoupe.lift, 0.0, td),
            baseSize = lerpWithDefault(fromLoupe.baseSize, toLoupe.baseSize, LoupeGlass.DEFAULT_SIZE, td),
            maxZoom = lerpWithDefault(fromLoupe.maxZoom, toLoupe.maxZoom, LOUPE_DEFAULT_MAX_ZOOM, td),
            cornerRadius = lerpWithDefault(fromLoupe.cornerRadius, toLoupe.cornerRadius, LoupeGlass.DEFAULT_CORNER_RADIUS, td),
            aspectRatio = lerpWithDefault(fromLoupe.aspectRatio, toLoupe.aspectRatio, LOUPE_DEFAULT_ASPECT_RATIO, td),
            // Without an anchor the lens is on its target's centre, and only the stage knows where that
            // is: it blends from there to the one anchor by this share.
            anchor = lerpNullableVec2(fromLoupe.anchor, toLoupe.anchor, td),
            anchorShare = when {
                fromLoupe.anchor == null && toLoupe.anchor != null -> td
                fromLoupe.anchor != null && toLoupe.anchor == null -> 1.0 - td
                else -> 1.0
            },
            thickness = lerpWithDefault(fromLoupe.thickness, toLoupe.thickness, LOUPE_DEFAULT_THICKNESS, td),
            ior = lerpWithDefault(fromLoupe.ior, toLoupe.ior, LOUPE_DEFAULT_IOR, td),
            dispersion = lerpWithDefault(fromLoupe.dispersion, toLoupe.dispersion, LOUPE_DEFAULT_DISPERSION, td),
            // A lens without a solid fill shows the slide's background, so there is no colour to blend.
            lensFill = if (fromLoupe.lensFill is Fill.Solid && toLoupe.lensFill is Fill.Solid) {
                interpolateFill(fromLoupe.lensFill, toLoupe.lensFill, clampedT, colorResolver)
            } else {
                base.lensFill
            },
        )
    } else {
        if (clampedT >= 0.5f) toLoupe else fromLoupe
    }

    val fromMark = from.mark
    val toMark = to.mark
    val mark = if (fromMark != null && toMark != null) {
        interpolateMark(fromMark, toMark, clampedT, colorResolver)
    } else {
        if (clampedT >= 0.5f) toMark else fromMark
    }

    return (if (clampedT >= 0.5f) to else from).copy(
        frame = frame,
        offset = offset,
        opacity = opacity,
        rotation = rotation,
        scale = scale,
        origin = origin,
        shape = shape,
        image = interpolateImage(from.image, to.image, clampedT, colorResolver),
        text = text,
        stack = stack,
        row = row,
        column = column,
        code = code,
        connector = connector,
        loupe = loupe,
        mark = mark,
        table = if (blendTable) blendedTable(from, to, clampedT) else to.table,
    )
}

/** The table of [to], with how far it is from the one of [from] when they differ. */
private fun blendedTable(from: NodeSpec, to: NodeSpec, share: Float): TablePayload? {
    val a = from.table
    val b = to.table
    if (a == null || b == null || a == b) return b
    return b.copy(blend = TableBlend(TableChange(a, b, from.frame, to.frame), share))
}

/**
 * [end] (one of [from] and [to]) while a curve such as a spring is past it: [t] is below 0 or above 1.
 * Position, size, rotation and scale keep following the curve, so the motion bounces instead of
 * stopping. Everything else stays at [end]. Without [interpolatePosition] a motion path moves the
 * node, so the position stays the one of [from], as it does before the curve reaches the end.
 */
private fun pastEnd(end: NodeSpec, from: NodeSpec, to: NodeSpec, t: Double, interpolatePosition: Boolean): NodeSpec {
    fun beyond(a: Double?, b: Double?, atEnd: Double?): Double? = if (a != null && b != null) lerpDouble(a, b, t) else atEnd
    // A size or scale that ends at 0 must not turn negative.
    fun length(a: Double?, b: Double?, atEnd: Double?): Double? =
        beyond(a, b, atEnd).let { if (it != null && a != null && b != null && a >= 0.0 && b >= 0.0) it.coerceAtLeast(0.0) else it }
    val a = from.frame
    val b = to.frame
    val frame = end.frame?.let { f ->
        FrameSpec(
            x = if (interpolatePosition) beyond(a?.x, b?.x, f.x) else a?.x ?: b?.x,
            y = if (interpolatePosition) beyond(a?.y, b?.y, f.y) else a?.y ?: b?.y,
            w = length(a?.w, b?.w, f.w),
            h = length(a?.h, b?.h, f.h),
        )
    }
    val scaleA = from.scale ?: ScaleValue.Identity
    val scaleB = to.scale ?: ScaleValue.Identity
    val scale = if (scaleA == scaleB) {
        end.scale
    } else {
        val x = length(scaleA.scaleX, scaleB.scaleX, null)!!
        val y = length(scaleA.scaleY, scaleB.scaleY, null)!!
        if (x == y) ScaleValue.Uniform(x) else ScaleValue.NonUniform(x, y)
    }
    val offset = if (from.offset == to.offset) end.offset else interpolateVec2(from.offset ?: Vec2(0.0, 0.0), to.offset ?: Vec2(0.0, 0.0), t)
    return end.copy(frame = frame, offset = offset, rotation = lerpDouble(from.rotation, to.rotation, t), scale = scale)
}

/**
 * Derives the frame against which [resolvedNode]'s [ShapeGeometry.Path] was authored at
 * [upToBeat] (and at or before [upToBuildIndex] when evaluating mid-beat sequential `change`
 * builds). Walks completed `Build.Change` builds in order and returns the `frame` produced by the
 * last completed `Build.Change` that actually altered `shape.geometry`, or [rawNode]'s base `frame`
 * otherwise. Returns `null` if [resolvedNode] is not a [ShapeGeometry.Path] or lacks explicit `w`/`h`.
 */
internal fun resolveAuthoredShapeReferenceSize(
    rawNode: NodeSpec,
    resolvedNode: NodeSpec,
    upToBeat: Int,
    resolveNodeAfterBuild: (NodeSpec, Int) -> NodeSpec = JsonMergePatch::resolveNodeAfterBuild,
    upToBuildIndex: Int? = null,
): Size? {
    val resolvedGeom = resolvedNode.shape?.geometry as? ShapeGeometry.Path ?: return null
    var authoredFrame: FrameSpec? = rawNode.frame
    var prevGeom = rawNode.shape?.geometry

    for ((idx, build) in rawNode.builds.withIndex()) {
        if (build !is Build.Change) continue
        val included = when {
            build.beat < upToBeat -> true
            build.beat == upToBeat -> upToBuildIndex == null || idx <= upToBuildIndex
            else -> false
        }
        if (!included) continue
        val after = resolveNodeAfterBuild(rawNode, idx)
        val afterGeom = after.shape?.geometry
        if (afterGeom != prevGeom) {
            authoredFrame = after.frame
            prevGeom = afterGeom
        }
    }

    val frame = if (prevGeom == resolvedGeom) authoredFrame else resolvedNode.frame
    val w = frame?.w?.toFloat() ?: return null
    val h = frame.h?.toFloat() ?: return null
    return Size(w, h)
}

internal data class InterpolatedShapeGeometryAndRef(
    val geometry: ShapeGeometry,
    val referenceSize: Size?,
)

/**
 * Single source of truth pairing interpolated [ShapeGeometry] with its authoring reference [Size].
 * When both endpoints share the exact same [ShapeGeometry.Path] and both have non-null authored
 * sizes, the reference size is interpolated continuously across [t] so mid-flight `t = 0.5` never
 * snaps; otherwise geometry and reference size switch together at `t = 0.5f`.
 */
internal fun interpolateShapeGeometryAndReference(
    fromGeometry: ShapeGeometry,
    toGeometry: ShapeGeometry,
    fromAuthoredSize: Size?,
    toAuthoredSize: Size?,
    t: Float,
): InterpolatedShapeGeometryAndRef {
    val p = t.coerceIn(0f, 1f)
    val geom = if (p >= 0.5f) toGeometry else fromGeometry
    val ref = if (fromGeometry is ShapeGeometry.Path &&
        fromGeometry == toGeometry &&
        fromAuthoredSize != null &&
        toAuthoredSize != null
    ) {
        Size(
            width = fromAuthoredSize.width + (toAuthoredSize.width - fromAuthoredSize.width) * p,
            height = fromAuthoredSize.height + (toAuthoredSize.height - fromAuthoredSize.height) * p,
        )
    } else if (p < 0.5f) {
        fromAuthoredSize
    } else {
        toAuthoredSize
    }
    return InterpolatedShapeGeometryAndRef(geom, ref)
}

internal fun shapeReferenceSizeForInterpolation(
    fromGeometry: ShapeGeometry?,
    toGeometry: ShapeGeometry?,
    fromAuthoredSize: Size?,
    toAuthoredSize: Size?,
    t: Float,
): Size? {
    val p = t.coerceIn(0f, 1f)
    if (fromGeometry != null && toGeometry != null) {
        return interpolateShapeGeometryAndReference(
            fromGeometry = fromGeometry,
            toGeometry = toGeometry,
            fromAuthoredSize = fromAuthoredSize,
            toAuthoredSize = toAuthoredSize,
            t = p,
        ).referenceSize
    }
    return if (p < 0.5f) fromAuthoredSize else toAuthoredSize
}

internal fun resolveChangeShapeReferenceSize(
    rawNode: NodeSpec,
    fromNode: NodeSpec,
    toNode: NodeSpec,
    fromUpToBeat: Int,
    fromUpToBuildIndex: Int?,
    toUpToBeat: Int,
    toUpToBuildIndex: Int?,
    t: Float,
    resolveNodeAfterBuild: (NodeSpec, Int) -> NodeSpec,
): Size? {
    if (rawNode.kind != NodeKind.Shape) return null
    val fromAuthored = resolveAuthoredShapeReferenceSize(
        rawNode = rawNode,
        resolvedNode = fromNode,
        upToBeat = fromUpToBeat,
        resolveNodeAfterBuild = resolveNodeAfterBuild,
        upToBuildIndex = fromUpToBuildIndex,
    )
    val toAuthored = resolveAuthoredShapeReferenceSize(
        rawNode = rawNode,
        resolvedNode = toNode,
        upToBeat = toUpToBeat,
        resolveNodeAfterBuild = resolveNodeAfterBuild,
        upToBuildIndex = toUpToBuildIndex,
    )
    return shapeReferenceSizeForInterpolation(
        fromGeometry = fromNode.shape?.geometry,
        toGeometry = toNode.shape?.geometry,
        fromAuthoredSize = fromAuthored,
        toAuthoredSize = toAuthored,
        t = t,
    )
}

internal fun resolveTravellingShapeReferenceSize(
    rawFromNode: NodeSpec,
    fromNode: NodeSpec,
    rawToNode: NodeSpec,
    toNode: NodeSpec,
    fromSlideLastBeat: Int,
    moveProgress: Float,
    resolveFromNodeAfterBuild: (NodeSpec, Int) -> NodeSpec,
    resolveToNodeAfterBuild: (NodeSpec, Int) -> NodeSpec,
): Size? {
    if (toNode.kind != NodeKind.Shape && fromNode.kind != NodeKind.Shape) return null
    val fromAuthored = resolveAuthoredShapeReferenceSize(
        rawNode = rawFromNode,
        resolvedNode = fromNode,
        upToBeat = fromSlideLastBeat,
        resolveNodeAfterBuild = resolveFromNodeAfterBuild,
    )
    val toAuthored = resolveAuthoredShapeReferenceSize(
        rawNode = rawToNode,
        resolvedNode = toNode,
        upToBeat = 0,
        resolveNodeAfterBuild = resolveToNodeAfterBuild,
    )
    return shapeReferenceSizeForInterpolation(
        fromGeometry = fromNode.shape?.geometry,
        toGeometry = toNode.shape?.geometry,
        fromAuthoredSize = fromAuthored,
        toAuthoredSize = toAuthored,
        t = moveProgress,
    )
}

/**
 * Where a text area draws its text between two vertical alignments, or `null` when both are the same.
 * A text box is as tall as its text, so a change from or to one has no way in between.
 */
private fun interpolateVerticalBias(from: TextPayload, to: TextPayload, t: Float): Float? {
    if (from.isTextBox || to.isTextBox) return null
    val fromBias = from.textAreaVerticalBias()
    val toBias = to.textAreaVerticalBias()
    return if (fromBias == toBias) null else fromBias + (toBias - fromBias) * t
}

/**
 * How a line runs between its frames in [from] and [to]. A flat frame draws the line across its middle and
 * a higher one from corner to corner, so without this the line would jump on its way from one to the other.
 */
private fun interpolateLineRun(from: NodeSpec, to: NodeSpec, t: Float): LineRun? {
    fun atRest(node: NodeSpec): LineRun? {
        val shape = node.shape?.takeIf { it.geometry == ShapeGeometry.Line } ?: return null
        // A weight sets the size in place of the frame.
        if (node.weight != null) return null
        val width = node.frame?.w ?: return null
        val height = node.frame?.h ?: return null
        // The slide lays the frame out in whole pixels.
        return LineRun.inFrame(width.roundToInt().toFloat(), height.roundToInt().toFloat(), (shape.effectiveStroke?.width ?: 0.0).toFloat())
    }
    return atRest(from)?.blendedTo(atRest(to) ?: return null, t)
}

private fun isNearSquareCircleWithExplicitFrame(node: NodeSpec): Boolean {
    val w = node.frame?.w ?: return false
    val h = node.frame?.h ?: return false
    if (w <= 0.0 || h <= 0.0) return false
    return abs(w - h) <= max(1.0, min(2.0, max(w, h) * 0.02))
}

/**
 * The corner radius of a shape between [from] and [to]. A radius draws at most half of the shape's
 * short side, so a larger one (a pill) blends from or to that half. Two pills stay a pill.
 */
private fun interpolateCornerRadius(from: NodeSpec, to: NodeSpec, t: Double): Double =
    interpolateCornerRadius(from.shape?.cornerRadius ?: 0.0, to.shape?.cornerRadius ?: 0.0, from, to, t)

/** The radius between [a] on [from] and [b] on [to], each limited by the stored size of its element. */
private fun interpolateCornerRadius(a: Double, b: Double, from: NodeSpec, to: NodeSpec, t: Double): Double {
    val maxA = if (hasExplicitFrameExtent(from)) min(from.frame!!.w!!, from.frame!!.h!!) * 0.5 else Double.POSITIVE_INFINITY
    val maxB = if (hasExplicitFrameExtent(to)) min(to.frame!!.w!!, to.frame!!.h!!) * 0.5 else Double.POSITIVE_INFINITY
    if (a >= maxA && b >= maxB) {
        // The short side can change on the way, for example from a wide pill to a tall one.
        val width = lerpDouble(from.frame!!.w!!, to.frame!!.w!!, t)
        val height = lerpDouble(from.frame!!.h!!, to.frame!!.h!!, t)
        return min(width, height) * 0.5
    }
    return lerpDouble(min(a, maxA), min(b, maxB), t)
}

/**
 * The mark between [from] and [to]. A value that a mark leaves out blends from or to the one it
 * draws with. Between two styles only the colour blends: the other values mean different things.
 */
private fun interpolateMark(from: MarkPayload, to: MarkPayload, t: Float, colorResolver: DocumentColorResolver): MarkPayload {
    if (from == to) return to
    val a = MarkStyles.drawnColor(from)
    val b = MarkStyles.drawnColor(to)
    val base = if (t >= 0.5f) to else from
    val colored = if (a == b) base else base.copy(color = interpolateColorString(a, b, t, colorResolver))
    val style = MarkStyles.styleOf(from)
    if (style == null || style != MarkStyles.styleOf(to)) return colored
    val td = t.toDouble()
    return colored.copy(
        opacity = lerpDouble(MarkStyles.opacityOf(from, style), MarkStyles.opacityOf(to, style), td),
        extent = lerpWithDefault(from.extent, to.extent, MarkStyles.DEFAULT_EXTENT, td),
        padding = lerpWithDefault(from.padding, to.padding, MarkStyles.DEFAULT_PADDING, td),
        thickness = lerpWithDefault(from.thickness, to.thickness, MarkStyles.DEFAULT_THICKNESS, td),
        offset = lerpWithDefault(from.offset, to.offset, MarkStyles.DEFAULT_OFFSET, td),
    )
}

private fun hasExplicitFrameExtent(node: NodeSpec): Boolean =
    node.frame?.w != null && node.frame?.h != null

internal fun interpolateDocumentPadding(a: PaddingSpec?, b: PaddingSpec?, t: Double): PaddingSpec = PaddingSpec(
    left = lerpDouble(a?.left ?: 0.0, b?.left ?: 0.0, t),
    top = lerpDouble(a?.top ?: 0.0, b?.top ?: 0.0, t),
    right = lerpDouble(a?.right ?: 0.0, b?.right ?: 0.0, t),
    bottom = lerpDouble(a?.bottom ?: 0.0, b?.bottom ?: 0.0, t),
)

private fun interpolateFrame(
    a: FrameSpec?,
    b: FrameSpec?,
    t: Double,
    interpolatePosition: Boolean = true,
): FrameSpec? {
    if (a == null && b == null) return null
    return FrameSpec(
        x = if (interpolatePosition) lerpNullableDouble(a?.x, b?.x, t) else (a?.x ?: b?.x),
        y = if (interpolatePosition) lerpNullableDouble(a?.y, b?.y, t) else (a?.y ?: b?.y),
        w = lerpNullableDouble(a?.w, b?.w, t),
        h = lerpNullableDouble(a?.h, b?.h, t),
    )
}

private fun interpolateNullablePadding(a: PaddingSpec?, b: PaddingSpec?, t: Double): PaddingSpec? {
    if (a == null && b == null) return null
    return interpolateDocumentPadding(a, b, t)
}

private fun interpolateVec2(a: Vec2, b: Vec2, t: Double): Vec2 =
    Vec2(x = lerpDouble(a.x, b.x, t), y = lerpDouble(a.y, b.y, t))

private fun interpolateScale(a: ScaleValue?, b: ScaleValue?, t: Double): ScaleValue? {
    if (a == null && b == null) return null
    val sa = a ?: ScaleValue.Identity
    val sb = b ?: ScaleValue.Identity
    val sx = lerpDouble(sa.scaleX, sb.scaleX, t)
    val sy = lerpDouble(sa.scaleY, sb.scaleY, t)
    return if (sx == sy) ScaleValue.Uniform(sx) else ScaleValue.NonUniform(sx, sy)
}

/**
 * Whether the frame of this element is the size of its surface. A text box follows its text whatever
 * height it stores, and a code card can be narrower than its frame.
 */
private val NodeSpec.storesSurfaceSize: Boolean
    get() = code == null && frame?.w != null && layoutFrameHeight != null

/**
 * The surface between [a] on the element [from] and [b] on the element [to]. A padding that only one
 * side has goes from or to 0. Code does not use the padding of the result: see [CodePaddingBlend].
 */
internal fun interpolateSurface(
    a: SurfaceSpec?,
    b: SurfaceSpec?,
    from: NodeSpec,
    to: NodeSpec,
    t: Float,
    colorResolver: DocumentColorResolver,
): SurfaceSpec? {
    if (a == null && b == null) return null
    val base = if (t >= 0.5f) b ?: a!! else a ?: b!!
    val radiusA = a?.cornerRadius ?: 0.0
    val radiusB = b?.cornerRadius ?: 0.0
    val sized = from.storesSurfaceSize && to.storesSurfaceSize
    val corner = when {
        a?.cornerRadius == null && b?.cornerRadius == null -> null
        sized -> interpolateCornerRadius(radiusA, radiusB, from, to, t.toDouble())
        else -> lerpDouble(radiusA, radiusB, t.toDouble())
    }
    return base.copy(
        fill = interpolateFill(a?.fill, b?.fill, t, colorResolver),
        stroke = interpolateStroke(a?.stroke, b?.stroke, t, colorResolver),
        cornerRadius = corner,
        padding = if (a?.padding == b?.padding) base.padding else interpolateNullablePadding(a?.padding, b?.padding, t.toDouble()),
        // Without a stored size, only the renderer can limit the two radii: see [drawnCornerRadius].
        cornerRadiusFrom = if (sized) 0.0 else radiusA,
        cornerRadiusTo = if (sized) 0.0 else radiusB,
    )
}

/**
 * The fill between [a] and [b]. A fill that only one side has fades in or out. A solid colour blends
 * with a gradient as a gradient of that one colour. An image, and gradients of another shape, switch
 * at the midpoint.
 */
private fun interpolateFill(
    a: Fill?,
    b: Fill?,
    t: Float,
    colorResolver: DocumentColorResolver,
): Fill? {
    val from = a ?: b?.recolored { transparent(it, colorResolver) }
    val to = b ?: a?.recolored { transparent(it, colorResolver) }
    val blended = when {
        from is Fill.Solid && to is Fill.Solid ->
            blendColors(from.color, to.color, t, colorResolver)?.let { Fill.Solid(it) }
        from is Fill.Gradient && to is Fill.Gradient ->
            blendGradients(from.gradient, to.gradient, t, colorResolver)?.let { Fill.Gradient(it) }
        from is Fill.Solid && to is Fill.Gradient ->
            blendGradients(to.gradient.recolored { from.color }, to.gradient, t, colorResolver)?.let { Fill.Gradient(it) }
        from is Fill.Gradient && to is Fill.Solid ->
            blendGradients(from.gradient, from.gradient.recolored { to.color }, t, colorResolver)?.let { Fill.Gradient(it) }
        else -> null
    }
    return blended ?: if (t >= 0.5f) b else a
}

private fun Fill.recolored(color: (String) -> String): Fill = when (this) {
    is Fill.Solid -> Fill.Solid(color(this.color))
    is Fill.Gradient -> Fill.Gradient(gradient.recolored(color))
    is Fill.Image -> this
}

private fun GradientSpec.recolored(color: (String) -> String): GradientSpec =
    copy(stops = stops.map { it.copy(color = color(it.color)) })

/** [spec] with no opacity; a colour that does not resolve stays as it is. */
private fun transparent(spec: String, colorResolver: DocumentColorResolver): String =
    colorResolver.resolveOrNull(spec)?.let { colorToHexArgb(it.copy(alpha = 0f)) } ?: spec

/** The colour between [a] and [b], or `null` when one of them does not resolve. */
private fun blendColors(a: String, b: String, t: Float, colorResolver: DocumentColorResolver): String? {
    val ca = colorResolver.resolveOrNull(a) ?: return null
    val cb = colorResolver.resolveOrNull(b) ?: return null
    return colorToHexArgb(lerpColor(ca, cb, t))
}

/**
 * Whether the two gradients draw the same shape. A field that is left out has its default, and a field
 * that the type does not use (`angle` on a radial gradient) does not count.
 */
private fun GradientSpec.drawsTheShapeOf(other: GradientSpec): Boolean = type == other.type && when (type) {
    GradientType.Linear -> (angle ?: DEFAULT_GRADIENT_ANGLE) == (other.angle ?: DEFAULT_GRADIENT_ANGLE)
    GradientType.Radial -> radius == other.radius &&
        (center?.x ?: 0.5) == (other.center?.x ?: 0.5) && (center?.y ?: 0.5) == (other.center?.y ?: 0.5)
}

/** Two gradients that differ only in their stop colours, blended. `null` when they differ in shape. */
private fun blendGradients(a: GradientSpec, b: GradientSpec, t: Float, colorResolver: DocumentColorResolver): GradientSpec? {
    if (a.stops.size != b.stops.size || !a.drawsTheShapeOf(b)) return null
    val stops = a.stops.zip(b.stops) { from, to ->
        if (from.at != to.at) return null
        to.copy(color = blendColors(from.color, to.color, t, colorResolver) ?: return null)
    }
    return b.copy(stops = stops)
}

/**
 * The image between [a] and [b]. Two tints on the same file blend. Everything else switches at the
 * midpoint, also a tint that only one side has: a tint replaces the colours of the image.
 */
private fun interpolateImage(a: ImagePayload?, b: ImagePayload?, t: Float, colorResolver: DocumentColorResolver): ImagePayload? {
    val base = if (t >= 0.5f) b else a
    if (a == null || b == null || a.src != b.src) return base
    val from = a.tint
    val to = b.tint
    if (from == null || to == null || from == to) return base
    val tint = blendColors(from, to, t, colorResolver) ?: return base
    return (if (t >= 0.5f) b else a).copy(tint = tint)
}

private fun interpolateStroke(
    a: StrokeSpec?,
    b: StrokeSpec?,
    t: Float,
    colorResolver: DocumentColorResolver,
): StrokeSpec? {
    // A stroke that only one side has fades in or out at its own width.
    val from = a ?: b?.let { it.copy(color = transparent(it.color, colorResolver)) } ?: return null
    val to = b ?: from.copy(color = transparent(from.color, colorResolver))
    val col = interpolateColorString(from.color, to.color, t, colorResolver) ?: to.color
    return (if (t >= 0.5f) to else from).copy(
        color = col,
        width = lerpDouble(from.width, to.width, t.toDouble()),
    )
}

private fun interpolateColorString(
    a: String?,
    b: String?,
    t: Float,
    colorResolver: DocumentColorResolver,
): String? {
    if (a == null && b == null) return null
    val ca = a?.let { colorResolver.resolveOrNull(it) }
    val cb = b?.let { colorResolver.resolveOrNull(it) }
    if (ca != null && cb != null) {
        return colorToHexArgb(lerpColor(ca, cb, t))
    }
    return if (t >= 0.5f) b else a
}

internal fun colorToHexArgb(color: Color): String {
    val a = (color.alpha * 255f + 0.5f).toInt().coerceIn(0, 255)
    val r = (color.red * 255f + 0.5f).toInt().coerceIn(0, 255)
    val g = (color.green * 255f + 0.5f).toInt().coerceIn(0, 255)
    val b = (color.blue * 255f + 0.5f).toInt().coerceIn(0, 255)
    fun hex2(v: Int): String = v.toString(16).uppercase().padStart(2, '0')
    return "#${hex2(a)}${hex2(r)}${hex2(g)}${hex2(b)}"
}

private fun lerpDouble(a: Double, b: Double, t: Double): Double = a + (b - a) * t

/**
 * The payload a travelling text node renders at rest: [to], with axes interpolated along the move
 * when [from] differs from it only in axes. [colorResolver] supplies the coordinate of a tag that one
 * side leaves out (see [interpolateAxes]).
 */
internal fun restPayloadAlongMove(
    from: TextPayload,
    to: TextPayload,
    moveTrack: TrackPlan?,
    transitionSpec: TransitionSpec,
    clock: DeckClock,
    colorResolver: DocumentColorResolver? = null,
): TextPayload {
    if (from.axes == to.axes) return to
    val curve = moveTrack?.curve ?: transitionSpec.phases?.move?.curve ?: transitionSpec.curve ?: Curve.EaseInOut
    val durMs = (moveTrack?.durationMs ?: clock.effMs.toInt()).coerceAtLeast(1)
    val elapsedMs = (clock.t - (moveTrack?.startMs ?: 0).toFloat()).coerceIn(0f, durMs.toFloat())
    val progress = CurveEvaluator.evaluateFraction(curve, elapsedMs / durMs).toDouble()
    // A filled-in `wght` moves only the text that follows the block: a run with a weight keeps its own.
    return to.copy(
        axes = interpolateAxes(
            a = from.axes,
            b = to.axes,
            progress = progress,
            implicitA = { tag -> colorResolver?.implicitAxisCoordinate(from, tag) },
            implicitB = { tag -> colorResolver?.implicitAxisCoordinate(to, tag) },
        ),
    )
}

/**
 * Interpolates per-tag variable font axis coordinates. A tag set on one side only moves from (or
 * to) the coordinate the other side renders at without it, which [implicitA] / [implicitB] supply
 * (theme role axes, the weight for `wght`, the font's default); when that is unknown too, the tag
 * switches at the midpoint like other unpaired properties. Progress snaps to 1/[AXIS_PROGRESS_STEPS]
 * and values round to 1/100 of an axis unit, so the same time always yields the same coordinates
 * and one change derives at most `AXIS_PROGRESS_STEPS + 1` fonts however it is scrubbed: each
 * axis-derived font holds a native copy of the font file for the rest of the session.
 */
internal fun interpolateAxes(
    a: Map<String, Double>,
    b: Map<String, Double>,
    progress: Double,
    implicitA: (tag: String) -> Double? = { null },
    implicitB: (tag: String) -> Double? = { null },
): Map<String, Double> {
    if (a == b) return b
    if (a.isEmpty() && b.isEmpty()) return b
    val t = kotlin.math.round(progress * AXIS_PROGRESS_STEPS) / AXIS_PROGRESS_STEPS
    val out = LinkedHashMap<String, Double>(a.size + b.size)
    for (tag in a.keys + b.keys) {
        // A tag one side leaves out starts (or ends) at the coordinate that side renders at anyway.
        val from = a[tag] ?: implicitA(tag)
        val to = b[tag] ?: implicitB(tag)
        val value = when {
            from != null && to != null -> kotlin.math.round(lerpDouble(from, to, t) * 100.0) / 100.0
            t >= 0.5 -> b[tag]
            else -> a[tag]
        } ?: continue
        out[tag] = value
    }
    return out
}

private const val AXIS_PROGRESS_STEPS: Double = 128.0

private fun lerpNullableDouble(a: Double?, b: Double?, t: Double): Double? = when {
    a != null && b != null -> lerpDouble(a, b, t)
    t >= 0.5 -> b ?: a
    else -> a ?: b
}

/**
 * Blends two optional values, standing in [default] for a missing side so that setting or
 * clearing a field animates continuously. `null` on both sides stays `null`.
 */
internal fun lerpWithDefault(a: Double?, b: Double?, default: Double, t: Double): Double? =
    if (a == null && b == null) null else lerpDouble(a ?: default, b ?: default, t)

// Stock `LoupeStyle` values: what an omitted loupe field renders with.
private const val LOUPE_DEFAULT_MAX_ZOOM = 8.0
private const val LOUPE_DEFAULT_ASPECT_RATIO = 1.6

// Stock LoupeStyle glass optics.
private const val LOUPE_DEFAULT_THICKNESS = 1.0
private const val LOUPE_DEFAULT_IOR = 1.5
private const val LOUPE_DEFAULT_DISPERSION = 2.5

private fun lerpNullableVec2(a: Vec2?, b: Vec2?, t: Double): Vec2? = when {
    a != null && b != null -> Vec2(lerpDouble(a.x, b.x, t), lerpDouble(a.y, b.y, t))
    t >= 0.5 -> b ?: a
    else -> a ?: b
}

/**
 * Blends a property that may be an explicit override or derived (for example from a glass
 * loupe's lift). Unset on both sides stays unset, so it keeps following its source, unless
 * [sourceChanges] (the source itself appears or disappears); otherwise the resolved values on each
 * side are blended, so setting or clearing the override never jumps.
 */
internal fun lerpOverride(
    from: Double?,
    to: Double?,
    resolvedFrom: Double,
    resolvedTo: Double,
    t: Double,
    sourceChanges: Boolean = false,
): Double? = if (from == null && to == null && !sourceChanges) null else lerpDouble(resolvedFrom, resolvedTo, t)
