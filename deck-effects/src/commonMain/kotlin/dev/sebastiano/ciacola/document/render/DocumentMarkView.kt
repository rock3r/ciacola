package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.isSpecified
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.MarkGeometry
import dev.sebastiano.ciacola.document.MarkLine
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.document.MarkTextMetrics
import dev.sebastiano.ciacola.document.MarkerBand
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.clampedRange
import dev.sebastiano.ciacola.effects.LocalOverlayStageAnchorRegistry
import dev.sebastiano.ciacola.effects.LocalStageAnchorRegistry
import dev.sebastiano.ciacola.effects.StageAnchorRegistry
import dev.sebastiano.ciacola.effects.v2.PathTrimState
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Where a text renderer reports its laid-out text: for the marks anchored to it, and in Studio for
 * the in-place text editor, which reads it through [StageInspectionRegistry.textLayoutOf]. A text
 * node gets a sink only when a mark on the slide anchors it or when a Studio inspection registry is
 * present, so slides in Present render as before.
 */
class TextGlyphSink internal constructor(
    private val nodeIds: List<String>,
    private val registry: StageAnchorRegistry?,
    private val owner: Any,
    private val inspection: StageInspectionRegistry? = null,
    private val inspectionId: String? = null,
    private val motion: (() -> Unit)? = null,
) {
    /**
     * Whether a mark reads this text's glyphs. A renderer must then report a layout that matches
     * every frame it draws, not only the text at rest.
     */
    val anchorsMarks: Boolean
        get() = registry != null && nodeIds.isNotEmpty()

    /** Called by the renderer after it measures: the layout it draws, in its own coordinates. */
    fun onLayout(layout: TextLayoutResult?) {
        if (registry != null) for (id in nodeIds) registry.recordGlyphLayout(id, layout, owner)
        if (inspection != null && inspectionId != null) inspection.recordTextLayout(inspectionId, layout, owner)
    }

    /** Called when the renderer's layout is placed: the origin [onLayout]'s coordinates start at. */
    fun onPlaced(coords: LayoutCoordinates) {
        if (registry != null) for (id in nodeIds) registry.recordGlyphCoords(id, coords, owner, motion)
        if (inspection != null && inspectionId != null) inspection.recordTextCoordinates(inspectionId, coords, owner)
    }
}

/** The [TextGlyphSink] of the text node being rendered, or `null` when no mark anchors it. */
val LocalTextGlyphSink = compositionLocalOf<TextGlyphSink?> { null }

/** The ids of the text nodes that a mark on [slide] anchors, on any step. */
internal fun markAnchorIds(slide: SlideSpec?): Set<String> {
    if (slide == null) return emptySet()
    val out = HashSet<String>()
    fun walk(nodes: List<dev.sebastiano.ciacola.document.NodeSpec>) {
        for (n in nodes) {
            n.mark?.let { out += it.anchor }
            // A `change` build can move a mark to another text.
            for (b in n.builds) {
                if (b !is Build.Change) continue
                ((b.set["mark"] as? JsonObject)?.get("anchor") as? JsonPrimitive)?.takeIf { it.isString }?.let { out += it.content }
            }
            walk(n.children)
        }
    }
    walk(slide.nodes)
    return out
}

/**
 * Runs [content] with a [TextGlyphSink] for [nodeId] when a mark on [slide] anchors it, and as is
 * otherwise. During a Magic Move, the travelling text also reports its glyphs for a mark on the
 * [outgoing] slide that anchors it as [outgoingId], which differs from [nodeId] when a `match` key
 * pairs the two texts.
 */
@Composable
internal fun ProvideTextGlyphSink(
    nodeId: String,
    slide: SlideSpec?,
    outgoing: SlideSpec? = null,
    outgoingId: String = nodeId,
    reportLayoutForEditing: Boolean = false,
    /** The mark anchors of [slide] when the caller already has them. */
    anchorIds: Set<String>? = null,
    /** Reads the state that moves the text by graphics layers alone; see [StageAnchorRegistry.recordGlyphCoords]. */
    motion: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val ids = remember(slide, outgoing, nodeId, outgoingId, anchorIds) {
        buildList {
            if (nodeId in (anchorIds ?: markAnchorIds(slide))) add(nodeId)
            if (outgoing != null && outgoingId !in this && outgoingId in markAnchorIds(outgoing)) add(outgoingId)
        }
    }
    val registry = LocalStageAnchorRegistry.current?.takeIf { ids.isNotEmpty() }
    // Studio's in-place text editor draws its caret from the layout of the node at rest.
    val inspection = if (reportLayoutForEditing) LocalStageInspectionRegistry.current else null
    if (registry == null && inspection == null) {
        content()
        return
    }
    val owner = remember(nodeId) { Any() }
    val sink = remember(ids, registry, owner, inspection, nodeId, motion) {
        TextGlyphSink(ids, registry, owner, inspection, nodeId, motion)
    }
    DisposableEffect(registry, ids, owner, inspection, nodeId) {
        onDispose {
            if (registry != null) for (id in ids) registry.removeGlyphs(id, owner)
            inspection?.removeTextLayout(nodeId, owner)
        }
    }
    CompositionLocalProvider(LocalTextGlyphSink provides sink, content = content)
}

/** [MarkTextMetrics] read from the text layout the stage draws. */
class LayoutMarkMetrics(private val layout: TextLayoutResult) : MarkTextMetrics {
    private val text = layout.layoutInput.text.text
    override val textLength: Int get() = text.length
    override val lineCount: Int get() = layout.lineCount
    override fun lineStart(line: Int): Int = layout.getLineStart(line)
    override fun lineEnd(line: Int): Int = layout.getLineEnd(line)
    override fun lineTop(line: Int): Float = layout.getLineTop(line)
    override fun lineBottom(line: Int): Float = layout.getLineBottom(line)
    override fun lineBaseline(line: Int): Float = layout.getLineBaseline(line)
    override fun charLeft(offset: Int): Float = layout.getBoundingBox(offset).left
    override fun charRight(offset: Int): Float = layout.getBoundingBox(offset).right
    override fun charAt(offset: Int): Char = text[offset]
    override fun isRightToLeft(offset: Int): Boolean = layout.getBidiRunDirection(offset) == ResolvedTextDirection.Rtl
    override fun isLineRightToLeft(line: Int): Boolean = layout.getParagraphDirection(layout.getLineStart(line)) == ResolvedTextDirection.Rtl

    override fun sizeShare(line: Int, start: Int, end: Int): Float {
        val textSize = layout.layoutInput.style.fontSize
        if (!textSize.isSp || textSize.value <= 0f) return 1f
        val spans = layout.layoutInput.text.spanStyles.filter { it.item.fontSize.isSpecified }
        if (spans.isEmpty()) return 1f
        fun sizeAt(offset: Int): Float =
            spans.lastOrNull { offset in it.start until it.end }?.item?.fontSize?.let { if (it.isEm) it.value * textSize.value else it.value } ?: textSize.value
        // The size of the whole text counts on every line, also where no letter has it.
        val tallest = (layout.getLineStart(line) until layout.getLineEnd(line)).maxOfOrNull(::sizeAt) ?: return 1f
        return (start until end).maxOf(::sizeAt) / max(tallest, textSize.value)
    }
}

/** The look of one mark, resolved from its payload. */
internal class MarkLook(payload: MarkPayload, colorResolver: DocumentColorResolver) {
    val style: String? = MarkStyles.styleOf(payload)
    val marker: Boolean = MarkStyles.shapeOf(payload) != MarkStyles.SHAPE_RECT
    val color: Color = colorResolver.resolve(
        payload.color ?: MarkStyles.defaultColor(style ?: MarkStyles.HIGHLIGHTER),
        colorResolver.baseTheme.colors.accent,
    )
    val opacity: Float = MarkStyles.opacityOf(payload, style ?: MarkStyles.HIGHLIGHTER).toFloat()
    val extent: Float = (payload.extent ?: MarkStyles.DEFAULT_EXTENT).toFloat().coerceIn(0.05f, 2f)
    val padding: Float = (payload.padding ?: MarkStyles.DEFAULT_PADDING).toFloat().coerceIn(-0.5f, 2f)
    val thickness: Float = (payload.thickness ?: MarkStyles.DEFAULT_THICKNESS).toFloat().coerceIn(0.005f, 1f)
    val offset: Float = (payload.offset ?: MarkStyles.DEFAULT_OFFSET).toFloat().coerceIn(-1f, 2f)
    val seed: Int = payload.seed ?: 1

    /** How far the mark draws past its lines, as a fraction of the line height. */
    val overhang: Float = markOverhang(style, extent, thickness, offset)
}

/**
 * How far a mark of [style] draws past its lines on any side, as a fraction of the line height.
 * An underline's stroke is centred [offset] line heights below the baseline. It reaches
 * `offset + thickness / 2` below the baseline, which can be below the line's bottom. With a
 * negative offset it reaches `thickness / 2 - offset` above the baseline, and the baseline can be
 * as high as the line's top.
 */
internal fun markOverhang(style: String?, extent: Float, thickness: Float, offset: Float): Float = when (style) {
    MarkStyles.UNDERLINE -> max(0f, max(offset + thickness, thickness / 2f - offset))
    MarkStyles.BOX -> thickness
    MarkStyles.HIGHLIGHTER -> max(0f, (extent - 1f) / 2f) + 0.06f
    else -> thickness
}

/**
 * The marked lines of [payload] in the anchored text's own coordinates, cached until the text
 * layout or the range changes.
 */
internal class MarkLinesCache {
    private var layout: TextLayoutResult? = null
    private var start = -1
    private var end: Int? = null
    private var padding = Float.NaN
    private var lines: List<MarkLine> = emptyList()

    fun linesFor(layout: TextLayoutResult, payload: MarkPayload, padding: Float): List<MarkLine> {
        if (layout === this.layout && payload.start == start && payload.end == end && padding == this.padding) return lines
        this.layout = layout
        start = payload.start
        end = payload.end
        this.padding = padding
        val metrics = LayoutMarkMetrics(layout)
        val range = payload.clampedRange(metrics.textLength)
        lines = if (range == null) emptyList() else MarkGeometry.padded(MarkGeometry.lines(metrics, range), padding)
        return lines
    }
}

/**
 * The anchored text's layout and coordinates: the Magic Move overlay's first, then the slide's. The
 * calling layout or draw runs again when the text moves, also while the slide rests.
 */
private fun glyphsFor(anchor: String, overlay: StageAnchorRegistry?, slide: StageAnchorRegistry?): Pair<TextLayoutResult, LayoutCoordinates>? =
    overlay?.glyphsOf(anchor) ?: slide?.glyphsOf(anchor)

/**
 * Where [markBox] placed a mark. The mark's draw reads it: a text that its container's layout moves
 * can be placed after the mark, and the box then follows one frame later. Without this read the ink
 * keeps the offset to the old box and moves twice as far as the text.
 */
internal class MarkBoxPlace {
    var topLeft: IntOffset by mutableStateOf(IntOffset.Zero)
}

/**
 * Sizes a mark node to the area its lines cover on stage, so it is selected, outlined and faded
 * like any other node of that size. The node still reports the whole parent area to its parent,
 * like a connector, and places its content over the anchored text.
 */
@Composable
internal fun Modifier.markBox(
    payloadProvider: () -> MarkPayload,
    place: MarkBoxPlace,
    frameTick: () -> Unit = {},
    look: () -> MarkLook,
): Modifier {
    val overlay = LocalOverlayStageAnchorRegistry.current
    val slide = LocalStageAnchorRegistry.current
    val host = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val cache = remember { MarkLinesCache() }
    val matrix = remember { Matrix() }
    return this
        .onPlaced { host[0] = it }
        .layout { measurable, constraints ->
            val w = if (constraints.hasBoundedWidth) constraints.maxWidth else constraints.minWidth
            val h = if (constraints.hasBoundedHeight) constraints.maxHeight else constraints.minHeight
            // Reading the clock lays the box out again on every frame its slide animates, so the box
            // follows text that moves (Magic Move) and a fading layer does not clip the ink.
            frameTick()
            val payload = payloadProvider()
            val glyphs = glyphsFor(payload.anchor, overlay, slide)
            val hostCoords = host[0]?.takeIf { it.isAttached }
            var box: Rect? = null
            if (glyphs != null && hostCoords != null && glyphs.second.isAttached) {
                val lk = look()
                val lines = cache.linesFor(glyphs.first, payload, lk.padding)
                if (lines.isNotEmpty()) {
                    var local = Rect(
                        lines.minOf { it.left },
                        lines.minOf { it.top },
                        lines.maxOf { it.right },
                        lines.maxOf { it.bottom },
                    )
                    val grow = lines.maxOf { it.height } * lk.overhang
                    local = local.inflate(grow)
                    matrix.reset()
                    runCatching { hostCoords.transformFrom(glyphs.second, matrix) }.getOrNull()?.let { box = matrix.map(local) }
                }
            }
            val b = box
            if (b == null || b.isEmpty) {
                val placeable = measurable.measure(Constraints.fixed(0, 0))
                layout(w, h) { placeable.place(0, 0) }
            } else {
                val left = floor(b.left).toInt()
                val top = floor(b.top).toInt()
                val bw = (ceil(b.right).toInt() - left).coerceAtLeast(1)
                val bh = (ceil(b.bottom).toInt() - top).coerceAtLeast(1)
                val placeable = measurable.measure(Constraints.fixed(bw, bh))
                place.topLeft = IntOffset(left, top)
                layout(w, h) { placeable.place(left, top) }
            }
        }
}

/**
 * Draws a `mark` node: a highlighter band, underline, strike-through or box over a range of the
 * anchored text's glyphs. [pathTrimProvider] is the pen ([dev.sebastiano.ciacola.effects.v2.MarkPenEffects]):
 * the part of the mark that is inked while it draws in or erases. [frameProvider] gives the node's
 * coordinates outside its build effects, so layer effects still move and scale the ink. A mark
 * whose anchor is not on stage, or whose range covers nothing, draws nothing.
 */
@Composable
internal fun DocumentMarkPayloadView(
    payload: MarkPayload,
    colorResolver: DocumentColorResolver,
    modifier: Modifier,
    pathTrimProvider: (() -> PathTrimState?)?,
    payloadProvider: (() -> MarkPayload)?,
    frameTick: () -> Unit,
    place: MarkBoxPlace,
    frameProvider: (() -> LayoutCoordinates?)? = null,
) {
    val overlay = LocalOverlayStageAnchorRegistry.current
    val slide = LocalStageAnchorRegistry.current
    if (overlay == null && slide == null) return
    val canvasCoords = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val cache = remember { MarkLinesCache() }
    val matrix = remember { Matrix() }
    val bandPath = remember { Path() }
    // Keyed by the colour resolver too: a theme or palette edit swaps the resolver, not the payload.
    val lookCache = remember(colorResolver) { arrayOfNulls<Pair<MarkPayload, MarkLook>>(1) }
    Canvas(modifier = modifier.fillMaxSize().onPlaced { canvasCoords[0] = it }) {
        // Reading the clock redraws the mark every frame its slide animates, so it follows the text.
        frameTick()
        place.topLeft
        val active = payloadProvider?.invoke() ?: payload
        val look = lookCache[0]?.takeIf { it.first == active }?.second
            ?: MarkLook(active, colorResolver).also { lookCache[0] = active to it }
        val style = look.style ?: return@Canvas
        val trim = pathTrimProvider?.invoke() ?: PathTrimState.Full
        if (trim.alpha <= 0f || trim.endFraction <= trim.startFraction) return@Canvas
        val (layout, glyphCoords) = glyphsFor(active.anchor, overlay, slide) ?: return@Canvas
        // Glyphs map into the frame outside the mark's build effects, so a layer effect that moves
        // or scales the mark moves or scales its ink. Without a frame, they map into the canvas.
        val coords = frameProvider?.invoke()?.takeIf { it.isAttached } ?: canvasCoords[0]?.takeIf { it.isAttached } ?: return@Canvas
        if (!glyphCoords.isAttached) return@Canvas
        val lines = cache.linesFor(layout, active, look.padding)
        if (lines.isEmpty()) return@Canvas
        val spans = MarkGeometry.penSpans(lines, trim.startFraction, trim.endFraction)
        if (spans.isEmpty()) return@Canvas
        matrix.reset()
        runCatching { coords.transformFrom(glyphCoords, matrix) }.getOrNull() ?: return@Canvas
        withTransform({ transform(matrix) }) {
            drawMark(style, look, lines, spans, bandPath)
        }
    }
}

private fun DrawScope.drawMark(
    style: String,
    look: MarkLook,
    lines: List<MarkLine>,
    spans: List<dev.sebastiano.ciacola.document.MarkSpan>,
    bandPath: Path,
) {
    val ink = look.color.copy(alpha = 1f)
    val layerAlpha = (look.opacity * look.color.alpha).coerceIn(0f, 1f)
    if (layerAlpha <= 0f) return
    var bounds = Rect(Offset.Zero, Size.Zero)
    for (s in spans) {
        val line = lines[s.line]
        val r = Rect(s.left, line.top, s.right, line.bottom).inflate(line.height * (look.overhang + 0.1f))
        bounds = if (bounds.isEmpty) r else Rect(min(bounds.left, r.left), min(bounds.top, r.top), max(bounds.right, r.right), max(bounds.bottom, r.bottom))
    }
    // One layer at the mark's opacity: where bands or strokes overlap they do not darken.
    drawIntoCanvas { it.saveLayer(bounds, Paint().apply { alpha = layerAlpha }) }
    for (s in spans) {
        val line = lines[s.line]
        val h = line.height
        when (style) {
            MarkStyles.HIGHLIGHTER -> if (look.marker) {
                drawMarkerBand(line, s.left, s.right, look, s.line, ink, bandPath)
            } else {
                val bandH = h * look.extent
                val top = (line.top + line.bottom) / 2f - bandH / 2f
                drawRect(ink, topLeft = Offset(s.left, top), size = Size(s.right - s.left, bandH))
            }
            MarkStyles.UNDERLINE -> {
                val y = line.baseline + h * look.offset
                val t = h * look.thickness
                drawLine(ink, Offset(s.left + t / 2f, y), Offset(max(s.left + t / 2f, s.right - t / 2f), y), strokeWidth = t, cap = StrokeCap.Round)
            }
            MarkStyles.STRIKE -> {
                // Through the middle of the lower-case letters: a little above half the cap height.
                val y = line.baseline - (line.baseline - line.top) * 0.36f * line.sizeShare
                val t = h * look.thickness
                drawLine(ink, Offset(s.left + t / 2f, y), Offset(max(s.left + t / 2f, s.right - t / 2f), y), strokeWidth = t, cap = StrokeCap.Round)
            }
            MarkStyles.BOX -> {
                val t = h * look.thickness
                val isFirst = s.left <= line.left + 0.5f
                val isLast = s.right >= line.right - 0.5f
                val top = line.top + t / 2f
                val bottom = line.bottom - t / 2f
                val path = Path().apply {
                    // The box draws as one pen stroke: top edge, right side, bottom edge, left side.
                    moveTo(s.left, top)
                    lineTo(s.right, top)
                    if (isLast) lineTo(s.right, bottom) else moveTo(s.right, bottom)
                    lineTo(s.left, bottom)
                    if (isFirst) lineTo(s.left, top)
                }
                drawPath(path, ink, style = Stroke(width = t, cap = StrokeCap.Round))
            }
        }
    }
    drawIntoCanvas { it.restore() }
}

/** A felt-tip band: uneven edges, rounded ragged ends, a slight tilt, and darker ink streaks. */
private fun DrawScope.drawMarkerBand(
    line: MarkLine,
    left: Float,
    right: Float,
    look: MarkLook,
    lineIndex: Int,
    ink: Color,
    path: Path,
) {
    val pts = MarkerBand.outline(line, left, right, look.extent, look.seed, lineIndex)
    if (pts.isEmpty()) return
    path.reset()
    path.moveTo(pts[0], pts[1])
    var i = 2
    while (i < pts.size) {
        path.lineTo(pts[i], pts[i + 1])
        i += 2
    }
    path.close()
    // The band is lighter than the streaks, so the layer's opacity reads as the ink's density.
    drawPath(path, ink.copy(alpha = 0.82f))
    clipPath(path) {
        val bandH = line.height * look.extent
        val streak = max(1f, bandH * 0.07f)
        val step = max(4f, bandH * 0.25f)
        for (k in 0..3) {
            val fraction = 0.14f + k * 0.24f
            val y0 = MarkerBand.edgeY(line, left, fraction, look.extent, look.seed, lineIndex)
            val y1 = MarkerBand.edgeY(line, right, fraction, look.extent, look.seed, lineIndex)
            var x = left
            // Short overlapping dashes along the edge curve, so a streak bends with the band.
            while (x < right) {
                val x2 = min(right, x + step)
                val ya = y0 + (y1 - y0) * ((x - left) / max(1f, right - left))
                val yb = y0 + (y1 - y0) * ((x2 - left) / max(1f, right - left))
                drawLine(ink, Offset(x, ya), Offset(x2, yb), strokeWidth = streak, alpha = 0.18f + 0.05f * (k % 2))
                x = x2
            }
        }
    }
}

/**
 * A mark as drawn where a node renders at rest, without its own builds (Magic Move travel).
 * [markProvider] gives the look of the current frame while it blends to another slide's.
 */
@Composable
internal fun StaticMarkView(
    payload: MarkPayload,
    colorResolver: DocumentColorResolver,
    clockProvider: () -> Any,
    modifier: Modifier,
    markProvider: (() -> MarkPayload?)? = null,
) {
    val current = { payload.withLookOf(markProvider?.invoke()) }
    val lookCache = remember(colorResolver) { arrayOfNulls<Pair<MarkPayload, MarkLook>>(1) }
    val place = remember { MarkBoxPlace() }
    DocumentMarkPayloadView(
        payload = payload,
        colorResolver = colorResolver,
        modifier = Modifier.markBox(current, place) {
            val p = current()
            lookCache[0]?.takeIf { it.first == p }?.second ?: MarkLook(p, colorResolver).also { lookCache[0] = p to it }
        }.then(modifier),
        pathTrimProvider = null,
        payloadProvider = if (markProvider != null) current else null,
        frameTick = { clockProvider() },
        place = place,
    )
}

/** This mark, on its own text range, with the look of [mark]. A mark of another style only gives its colour. */
private fun MarkPayload.withLookOf(mark: MarkPayload?): MarkPayload = when {
    mark == null || mark == this -> this
    MarkStyles.styleOf(mark) != MarkStyles.styleOf(this) -> copy(color = MarkStyles.drawnColor(mark))
    else -> copy(
        color = MarkStyles.drawnColor(mark),
        opacity = mark.opacity,
        extent = mark.extent,
        padding = mark.padding,
        thickness = mark.thickness,
        offset = mark.offset,
    )
}
