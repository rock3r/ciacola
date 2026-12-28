package dev.sebastiano.ciacola.effects

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.HeadStyle
import dev.sebastiano.ciacola.document.LineHeads
import dev.sebastiano.ciacola.inspector.LocalStageDragPreview
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.LocalStageRootCoordinates
import dev.sebastiano.ciacola.theme.LocalDeckTheme
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Anchor edge on a stage element's bounding box for [ElementConnector]. */
enum class ConnectorAnchor { Auto, Top, Bottom, Start, End, Center }

/** Visual routing and arrowhead style for [ElementConnector]. */
enum class ConnectorStyle { Line, Arrow, CurvedArrow, Orthogonal, TreeEdge }

/**
 * The side a deck's `fromAnchor` / `toAnchor` names: [ConnectorAnchor.Auto] when unset, `null` when it
 * is not a side, so a caller can report it instead of drawing Auto silently. Case-insensitive; also
 * reads the older DECK-SCHEMA names `topCenter`, `bottomCenter`, `leftCenter` and `rightCenter`.
 */
fun connectorAnchorOf(raw: String?): ConnectorAnchor? = when (raw?.lowercase()) {
    null, "auto" -> ConnectorAnchor.Auto
    "top", "topcenter" -> ConnectorAnchor.Top
    "bottom", "bottomcenter" -> ConnectorAnchor.Bottom
    "start", "left", "leftcenter" -> ConnectorAnchor.Start
    "end", "right", "rightcenter" -> ConnectorAnchor.End
    "center" -> ConnectorAnchor.Center
    else -> null
}

/**
 * The style a deck's `style` names: [ConnectorStyle.Arrow] when unset, `null` when it is not a style.
 * Case-insensitive; also reads the older DECK-SCHEMA names `straight` (line), `elbow` (orthogonal) and
 * `curved` (curved arrow).
 */
fun connectorStyleOf(raw: String?): ConnectorStyle? = when (raw?.lowercase()) {
    null, "arrow" -> ConnectorStyle.Arrow
    "line", "straight" -> ConnectorStyle.Line
    "curvedarrow", "curved" -> ConnectorStyle.CurvedArrow
    "orthogonal", "elbow" -> ConnectorStyle.Orthogonal
    "treeedge" -> ConnectorStyle.TreeEdge
    else -> null
}

private val NoHeads = LineHeads(HeadStyle.None, HeadStyle.None)
private val FilledEndHead = LineHeads(HeadStyle.None, HeadStyle.Filled)

/**
 * The heads [connector] draws: its own, or the default of its style when it names none. A line and a
 * tree edge have no heads by default. The other styles have a filled head at the end.
 */
fun connectorHeadsOf(connector: ConnectorPayload): LineHeads = connector.heads
    ?: when (connectorStyleOf(connector.style)) {
        ConnectorStyle.Line, ConnectorStyle.TreeEdge -> NoHeads
        else -> FilledEndHead
    }

/** Resolved connector endpoints and outward anchor normals in local coordinate space. */
@Immutable
data class ConnectorEndpoints(
    val start: Offset,
    val end: Offset,
    val startNormal: Offset,
    val endNormal: Offset,
)

/**
 * Computes endpoints on [fromRect] and [toRect], resolving [ConnectorAnchor.Auto] to facing edges.
 * [direction] goes from the centre of the first element to the centre of the second one and picks those
 * edges. A line that is on its way passes the direction it has at rest, so its edges do not change.
 */
fun resolveConnectorEndpoints(
    fromRect: Rect,
    toRect: Rect,
    fromAnchor: ConnectorAnchor = ConnectorAnchor.Auto,
    toAnchor: ConnectorAnchor = ConnectorAnchor.Auto,
    gapPx: Float = 0f,
    layoutDirection: LayoutDirection = LayoutDirection.Ltr,
    direction: Offset = toRect.center - fromRect.center,
): ConnectorEndpoints {
    val (dx, dy) = direction
    val horiz = abs(dx) >= abs(dy)
    val resolvedFrom = when {
        fromAnchor != ConnectorAnchor.Auto -> fromAnchor
        horiz -> if (dx >= 0f) ConnectorAnchor.End else ConnectorAnchor.Start
        else -> if (dy >= 0f) ConnectorAnchor.Bottom else ConnectorAnchor.Top
    }
    val resolvedTo = when {
        toAnchor != ConnectorAnchor.Auto -> toAnchor
        horiz -> if (dx >= 0f) ConnectorAnchor.Start else ConnectorAnchor.End
        else -> if (dy >= 0f) ConnectorAnchor.Top else ConnectorAnchor.Bottom
    }
    val (rawStart, sNorm) = anchorPointAndNormal(fromRect, resolvedFrom, layoutDirection)
    val (rawEnd, eNorm) = anchorPointAndNormal(toRect, resolvedTo, layoutDirection)
    if (gapPx <= 0f) return ConnectorEndpoints(rawStart, rawEnd, sNorm, eNorm)

    val delta = rawEnd - rawStart
    val dist = hypot(delta.x, delta.y)
    val unit = if (dist > 1e-3f) Offset(delta.x / dist, delta.y / dist) else Offset.Zero
    val safeGap = gapPx.coerceAtMost(dist * 0.45f)
    return ConnectorEndpoints(
        start = rawStart + (if (sNorm != Offset.Zero) sNorm else unit) * safeGap,
        end = rawEnd + (if (eNorm != Offset.Zero) eNorm else -unit) * safeGap,
        startNormal = sNorm,
        endNormal = eNorm,
    )
}

/**
 * Builds the vector [Path] connecting [endpoints] according to [style]. [bendMarginPx] is how far an
 * orthogonal line goes past both ends when they are on the same side, see [connectorBend].
 */
fun buildConnectorPath(
    endpoints: ConnectorEndpoints,
    style: ConnectorStyle,
    destination: Path = Path(),
    bendMarginPx: Float = DEFAULT_CONNECTOR_BEND_MARGIN_PX,
): Path {
    destination.reset()
    val (start, end, sNorm, eNorm) = endpoints
    val dx = end.x - start.x
    val dy = end.y - start.y
    val dist = hypot(dx, dy)
    if (dist < 1e-3f) return destination

    destination.moveTo(start.x, start.y)
    when (style) {
        ConnectorStyle.Line, ConnectorStyle.Arrow -> destination.lineTo(end.x, end.y)
        ConnectorStyle.CurvedArrow -> {
            val pull = connectorCurvePullPx(dist)
            val cp1 = if (sNorm != Offset.Zero) start + sNorm * pull
            else Offset(start.x + dx * 0.35f - dy * 0.14f, start.y + dy * 0.35f + dx * 0.14f)
            val cp2 = if (eNorm != Offset.Zero) end + eNorm * pull
            else Offset(start.x + dx * 0.65f - dy * 0.14f, start.y + dy * 0.65f + dx * 0.14f)
            destination.cubicTo(cp1.x, cp1.y, cp2.x, cp2.y, end.x, end.y)
        }
        ConnectorStyle.Orthogonal -> when {
            abs(sNorm.x) > 0.5f && abs(eNorm.x) > 0.5f -> {
                val midX = connectorBend(start.x, end.x, sNorm.x, eNorm.x, bendMarginPx)
                destination.lineTo(midX, start.y); destination.lineTo(midX, end.y); destination.lineTo(end.x, end.y)
            }
            abs(sNorm.y) > 0.5f && abs(eNorm.y) > 0.5f -> {
                val midY = connectorBend(start.y, end.y, sNorm.y, eNorm.y, bendMarginPx)
                destination.lineTo(start.x, midY); destination.lineTo(end.x, midY); destination.lineTo(end.x, end.y)
            }
            abs(sNorm.x) > 0.5f -> { destination.lineTo(end.x, start.y); destination.lineTo(end.x, end.y) }
            else -> { destination.lineTo(start.x, end.y); destination.lineTo(end.x, end.y) }
        }
        ConnectorStyle.TreeEdge -> {
            val horizTree = abs(sNorm.x) > 0.5f || (sNorm == Offset.Zero && abs(dx) >= abs(dy))
            if (horizTree) {
                val midX = (start.x + end.x) * 0.5f
                destination.cubicTo(midX, start.y, midX, end.y, end.x, end.y)
            } else {
                val midY = (start.y + end.y) * 0.5f
                destination.cubicTo(start.x, midY, end.x, midY, end.x, end.y)
            }
        }
    }
    return destination
}

/**
 * Lightweight per-slide anchor coordinate registry populated unconditionally (including inside the
 * Overview thumbnail grid, where Studio inspection is suppressed) so [ElementConnector] always
 * resolves live element bounds.
 */
@Stable
class StageAnchorRegistry {
    private class AnchorRecord(
        var coords: LayoutCoordinates,
        var owner: Any,
        var lastBoundsInRoot: Rect,
        var motion: (() -> Unit)?,
    )

    private val records = HashMap<String, AnchorRecord>()
    private val versions = mutableStateMapOf<String, Int>()

    /**
     * Records where [elementId] is placed. [motion] reads the state that moves it by graphics layers
     * alone, its own or its containers'. Such a move places nothing again, so whoever draws to the
     * element reads that state too, through [readMotionOf] or [boundsRelativeTo].
     */
    fun record(elementId: String, coords: LayoutCoordinates?, owner: Any, motion: (() -> Unit)? = null) {
        if (coords == null || !coords.isAttached) return
        val currentBounds = runCatching {
            if (coords.isFlat) coords.findRootCoordinates().flatBoxOf(coords) else coords.boundsInRoot()
        }.getOrDefault(Rect.Zero)
        val existing = records[elementId]
        if (existing != null) {
            val unchanged = existing.coords === coords &&
                existing.owner === owner &&
                existing.lastBoundsInRoot == currentBounds
            existing.coords = coords
            existing.owner = owner
            existing.lastBoundsInRoot = currentBounds
            existing.motion = motion
            if (unchanged) return
        } else {
            records[elementId] = AnchorRecord(coords, owner, currentBounds, motion)
        }
        versions[elementId] = (versions[elementId] ?: 0) + 1
    }

    fun remove(elementId: String, owner: Any) {
        val existing = records[elementId] ?: return
        if (existing.owner === owner) {
            records.remove(elementId)
            versions.remove(elementId)
        }
    }

    fun versionOf(elementId: String): Int = versions[elementId] ?: 0

    /** Subscribes the calling draw to every move of [elementId]. */
    fun readMotionOf(elementId: String) {
        versions[elementId]
        records[elementId]?.motion?.invoke()
    }

    fun boundsRelativeTo(elementId: String, canvasCoords: LayoutCoordinates?): Rect? {
        readMotionOf(elementId)
        val cCoords = canvasCoords?.takeIf { it.isAttached } ?: return null
        val targetCoords = records[elementId]?.coords?.takeIf { it.isAttached } ?: return null
        val rect = runCatching {
            if (targetCoords.isFlat) cCoords.flatBoxOf(targetCoords) else cCoords.localBoundingBoxOf(targetCoords, clipBounds = false)
        }.getOrNull() ?: return null
        // A line can have no height or no width. An element with neither is not laid out yet, or scaled to nothing.
        return rect.takeIf { it.width > 0.5f || it.height > 0.5f }
    }

    // Text glyph layouts, for marks anchored to a range of a text node. Only text nodes that a mark
    // on the slide anchors record here (see `ProvideTextGlyphSink`).
    private class GlyphRecord(
        var owner: Any,
        var layout: TextLayoutResult?,
        var coords: LayoutCoordinates?,
        var lastBoundsInRoot: Rect = Rect.Zero,
        var motion: (() -> Unit)? = null,
    )

    private val glyphs = HashMap<String, GlyphRecord>()
    private val glyphVersions = mutableStateMapOf<String, Int>()

    /** Records the laid-out text of [elementId], as its renderer measured it. */
    fun recordGlyphLayout(elementId: String, layout: TextLayoutResult?, owner: Any) {
        val existing = glyphs[elementId]
        if (existing != null && existing.owner === owner && existing.layout === layout) return
        if (existing == null) glyphs[elementId] = GlyphRecord(owner, layout, null) else {
            existing.owner = owner
            existing.layout = layout
        }
        glyphVersions[elementId] = (glyphVersions[elementId] ?: 0) + 1
    }

    /**
     * Records where the text of [elementId] is placed: the origin of its layout. [motion] reads the
     * state that moves the text by graphics layers alone, with its own build effects and those of its
     * containers. Such a move places nothing again, so [glyphsOf] reads that state too.
     */
    fun recordGlyphCoords(elementId: String, coords: LayoutCoordinates?, owner: Any, motion: (() -> Unit)? = null) {
        if (coords == null || !coords.isAttached) return
        val bounds = runCatching { coords.boundsInRoot() }.getOrDefault(Rect.Zero)
        val existing = glyphs[elementId]
        if (existing == null) glyphs[elementId] = GlyphRecord(owner, null, coords, bounds, motion) else {
            existing.motion = motion
            if (existing.owner === owner && existing.coords === coords && existing.lastBoundsInRoot == bounds) return
            existing.owner = owner
            existing.coords = coords
            existing.lastBoundsInRoot = bounds
        }
        glyphVersions[elementId] = (glyphVersions[elementId] ?: 0) + 1
    }

    fun removeGlyphs(elementId: String, owner: Any) {
        val existing = glyphs[elementId] ?: return
        if (existing.owner === owner) {
            glyphs.remove(elementId)
            glyphVersions.remove(elementId)
        }
    }

    /**
     * The text layout of [elementId] and where it is placed, or `null` when it is not on stage.
     * Subscribes the calling layout or draw to every move of the text, so do not call it while composing.
     */
    fun glyphsOf(elementId: String): Pair<TextLayoutResult, LayoutCoordinates>? {
        glyphVersions[elementId]
        val record = glyphs[elementId] ?: return null
        record.motion?.invoke()
        val layout = record.layout ?: return null
        val coords = record.coords?.takeIf { it.isAttached } ?: return null
        return layout to coords
    }
}

/** Whether this element has no width or no height, such as a line in a frame of height 0. */
private val LayoutCoordinates.isFlat: Boolean get() = size.width == 0 || size.height == 0

/** The box around [target], which [isFlat]. Compose gives [Rect.Zero] for the bounds of such an element. */
private fun LayoutCoordinates.flatBoxOf(target: LayoutCoordinates): Rect {
    val a = localPositionOf(target, Offset.Zero)
    val b = localPositionOf(target, Offset(target.size.width.toFloat(), target.size.height.toFloat()))
    return Rect(minOf(a.x, b.x), minOf(a.y, b.y), maxOf(a.x, b.x), maxOf(a.y, b.y))
}

/** Provides the enclosing slide's [StageAnchorRegistry] to [ElementConnector] and stage elements. */
val LocalStageAnchorRegistry = compositionLocalOf<StageAnchorRegistry?> { null }

/** Provides the active cross-slide Overlay [StageAnchorRegistry] during `Cross(A, B)` transitions. */
val LocalOverlayStageAnchorRegistry = compositionLocalOf<StageAnchorRegistry?> { null }

/**
 * Draws a live stage-space connector between registered slide elements ([fromId] -> [toId]) using
 * [LocalStageAnchorRegistry] (with fallback to [LocalStageInspectionRegistry]), tracking element
 * drags, nudges, Overview thumbnails, and layout changes.
 */
@Composable
fun ElementConnector(
    fromId: String,
    toId: String,
    fromAnchor: ConnectorAnchor = ConnectorAnchor.Auto,
    toAnchor: ConnectorAnchor = ConnectorAnchor.Auto,
    style: ConnectorStyle = ConnectorStyle.Arrow,
    color: Color = LocalDeckTheme.current.colors.accent,
    strokeWidth: Dp = 2.5.dp,
    progress: () -> Float = { 1f },
    modifier: Modifier = Modifier,
    gap: Dp = 0.dp,
    dashPattern: Pair<Dp, Dp>? = null,
    headLength: Dp = 12.dp,
    headAngleDegrees: Float = 28f,
) {
    val anchorRegistry = LocalStageAnchorRegistry.current
    val overlayAnchorRegistry = LocalOverlayStageAnchorRegistry.current
    val inspectionRegistry = LocalStageInspectionRegistry.current
    if (anchorRegistry == null && overlayAnchorRegistry == null && inspectionRegistry == null) return
    val rootHolder = LocalStageRootCoordinates.current
    val dragPreview = LocalStageDragPreview.current
    var canvasCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val sourcePath = remember { Path() }
    val trimmedPath = remember { Path() }
    val headPath = remember { Path() }

    Canvas(modifier = modifier.fillMaxSize().onPlaced { canvasCoords = it }) {
        val p = progress().coerceIn(0f, 1f)
        if (p <= 0f) return@Canvas

        // Subscribe DrawScope to anchor placements, snapshot updates, and active drags.
        overlayAnchorRegistry?.versionOf(fromId)
        overlayAnchorRegistry?.versionOf(toId)
        anchorRegistry?.versionOf(fromId)
        anchorRegistry?.versionOf(toId)
        val fromSnap = inspectionRegistry?.nodes?.get(fromId)
        val toSnap = inspectionRegistry?.nodes?.get(toId)
        dragPreview?.offsetFor(fromId)
        dragPreview?.offsetFor(toId)

        val origin by lazy(LazyThreadSafetyMode.NONE) {
            resolveStageBounds(canvasCoords, rootHolder)?.topLeft ?: Offset.Zero
        }
        val fromLocal = overlayAnchorRegistry?.boundsRelativeTo(fromId, canvasCoords)
            ?: anchorRegistry?.boundsRelativeTo(fromId, canvasCoords)
            ?: (inspectionRegistry?.liveStageBoundsOf(fromId) ?: fromSnap?.stageBounds)
                ?.translate(-origin.x, -origin.y)
            ?: return@Canvas
        val toLocal = overlayAnchorRegistry?.boundsRelativeTo(toId, canvasCoords)
            ?: anchorRegistry?.boundsRelativeTo(toId, canvasCoords)
            ?: (inspectionRegistry?.liveStageBoundsOf(toId) ?: toSnap?.stageBounds)
                ?.translate(-origin.x, -origin.y)
            ?: return@Canvas
        val endpoints = resolveConnectorEndpoints(
            fromRect = fromLocal,
            toRect = toLocal,
            fromAnchor = fromAnchor,
            toAnchor = toAnchor,
            gapPx = gap.toPx(),
            layoutDirection = layoutDirection,
        )
        // Without a head, the line still keeps the distance it has with the default one.
        buildConnectorPath(endpoints, style, sourcePath, connectorBendMarginPx(headLength.coerceAtLeast(12.dp).toPx()))
        val tip = trimPath(sourcePath, p, trimmedPath) ?: return@Canvas

        val strokePx = strokeWidth.toPx()
        val pathEffect = dashPattern?.let { (on, off) ->
            PathEffect.dashPathEffect(floatArrayOf(on.toPx(), off.toPx()), 0f)
        }
        drawPath(
            path = trimmedPath,
            color = color,
            style = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = pathEffect),
        )
        if (style != ConnectorStyle.Line && headLength > 0.dp) {
            val headPx = arrowHeadLength(headLength.toPx(), p)
            if (headPx > 1f) drawConnectorArrowHead(headPath, tip.position, tip.tangent, headPx, headAngleDegrees, color, strokePx)
        }
    }
}

private fun anchorPointAndNormal(rect: Rect, anchor: ConnectorAnchor, dir: LayoutDirection): Pair<Offset, Offset> {
    val rtl = dir == LayoutDirection.Rtl
    return when (anchor) {
        ConnectorAnchor.Top -> Offset(rect.center.x, rect.top) to Offset(0f, -1f)
        ConnectorAnchor.Bottom -> Offset(rect.center.x, rect.bottom) to Offset(0f, 1f)
        ConnectorAnchor.Start -> if (rtl) Offset(rect.right, rect.center.y) to Offset(1f, 0f)
        else Offset(rect.left, rect.center.y) to Offset(-1f, 0f)
        ConnectorAnchor.End -> if (rtl) Offset(rect.left, rect.center.y) to Offset(-1f, 0f)
        else Offset(rect.right, rect.center.y) to Offset(1f, 0f)
        ConnectorAnchor.Center, ConnectorAnchor.Auto -> rect.center to Offset.Zero
    }
}

private fun DrawScope.drawConnectorArrowHead(
    headPath: Path,
    tip: Offset,
    tangent: Offset,
    lengthPx: Float,
    angleDegrees: Float,
    color: Color,
    strokeWidthPx: Float,
) {
    val base = atan2(tangent.y.toDouble(), tangent.x.toDouble())
    val spread = angleDegrees * PI / 180.0
    val lAngle = base + PI - spread
    val rAngle = base + PI + spread
    headPath.reset()
    headPath.moveTo(tip.x + (cos(lAngle) * lengthPx).toFloat(), tip.y + (sin(lAngle) * lengthPx).toFloat())
    headPath.lineTo(tip.x, tip.y)
    headPath.lineTo(tip.x + (cos(rAngle) * lengthPx).toFloat(), tip.y + (sin(rAngle) * lengthPx).toFloat())
    drawPath(headPath, color = color, style = Stroke(width = strokeWidthPx, cap = StrokeCap.Round, join = StrokeJoin.Round))
}
