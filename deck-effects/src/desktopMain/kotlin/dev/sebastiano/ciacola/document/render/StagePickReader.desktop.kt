package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asSkiaPath
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.toSize
import dev.sebastiano.ciacola.document.Affine2D
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlan
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TablePayload
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.effectiveStroke
import dev.sebastiano.ciacola.document.forStyle
import dev.sebastiano.ciacola.effects.v2.EffectBuildKind
import dev.sebastiano.ciacola.effects.v2.EffectClip
import dev.sebastiano.ciacola.effects.v2.LayerEffects
import dev.sebastiano.ciacola.effects.v2.LayerState
import dev.sebastiano.ciacola.effects.v2.SlideLayerComposition
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The elements at a point of the stage, and where the point is in the rendered picture. */
class StagePickResult(
    /** The point in pixels of the picture. */
    val pixel: Offset,
    /** Topmost first. */
    val elements: List<StagePickElement>,
    /** How opaque the colour of a `fadeThroughColor` transition is over both slides; `null` without one. */
    val veilOpacity: Double?,
    /** A loupe draws at the point, and what it magnifies there is not in [elements]. */
    val underLoupe: Boolean,
)

/** How much is known about what an element draws at the point. */
@Serializable
enum class StagePickMatch {
    /** The element paints at the point. Something above it can still cover it. */
    @SerialName("paint")
    Paint,

    /** The element is there, but whether it paints at the point itself is not known. */
    @SerialName("frame")
    Frame,
}

/** An element that is at the point. Every place and size is in stage units. */
@Serializable
data class StagePickElement(
    val id: String,
    val kind: String,
    val match: StagePickMatch,
    val slideId: String,
    /** Ids of the containers that hold the element, the outermost first. */
    val containers: List<String>,
    /** The place in the layout, without any transform, once the step that plays has ended. `null` for a connector. */
    val frame: StagePickFrame?,
    /** The smallest upright box around the frame as it is drawn at this moment. `null` for a connector. */
    val drawn: StagePickFrame?,
    val transform: StagePickTransform,
    /** With the opacity of its containers and its slide. For a container, that of its fill and stroke. */
    val opacity: Double,
    /** The builds that play now on the element and on its containers. */
    val builds: List<StagePickBuild>,
)

@Serializable
data class StagePickFrame(val x: Double, val y: Double, val w: Double, val h: Double)

/**
 * Everything that is applied to the element at this moment, added up: its own transform, its builds,
 * its containers and the slide transition.
 */
@Serializable
data class StagePickTransform(
    /** How far the centre is from the centre of the frame. */
    val translateX: Double,
    val translateY: Double,
    val scaleX: Double? = null,
    val scaleY: Double? = null,
    /** Degrees, clockwise. */
    val rotation: Double? = null,
    /**
     * Only when a 3D turn or a skew does not fit in a scale and a rotation: where the top left, top
     * right, bottom right and bottom left corners are drawn, each as `[x, y]`.
     */
    val corners: List<List<Double>>? = null,
)

@Serializable
data class StagePickBuild(
    /** The element that has the build: the picked one, or one of its containers. */
    val element: String,
    /** `enter`, `exit`, `emphasis` or `change`. */
    val kind: String,
    val effect: String? = null,
    /** 0-based beat. */
    val beat: Int,
    /** Share of the build's time that has passed, from 0 to 1, before its curve. */
    val progress: Double,
)

/** A stage that shows something for which [elementsAt] has no correct answer. */
class StagePickUnsupportedException(message: String) : IllegalStateException(message)

/**
 * What the last rendered frame draws at [point], in stage units. Call it on the thread that renders
 * the stage, before another frame is rendered.
 */
fun StagePicker.elementsAt(point: Offset): StagePickResult {
    val live = slides.filter { it.isOnStage() }
    val root = live.firstOrNull()?.stageRoot?.coordinates ?: error("No slide is on the stage")
    val cross = live.firstNotNullOfOrNull { it.cross }
    if (cross?.isMagicMoveActive == true) {
        throw StagePickUnsupportedException(
            "A point cannot be picked during a Magic Move, because the elements of both slides are drawn as one there. " +
                "Pick a moment before or after it.",
        )
    }
    val veil = cross?.evaluateComposition(live.first().ctx.clock, live.first().ctx.stageSize)?.veil?.alpha
    val readers = live.sortedByDescending { it.composition()?.zIndex ?: 0f }.map { StagePickSlideReader(it, root) }
    val covered = veil != null && veil >= 1f - MIN_VISIBLE_ALPHA
    return StagePickResult(
        pixel = root.localToRoot(point),
        elements = if (covered) emptyList() else readers.flatMap { it.elementsAt(point) },
        veilOpacity = veil?.toDouble()?.rounded(3),
        underLoupe = !covered && readers.any { it.hasLoupeAt(point) },
    )
}

/** The opacity at which the renderer leaves an element out. */
private const val MIN_VISIBLE_ALPHA = 0.0005f

private fun StagePickSlide.isOnStage(): Boolean {
    if (stageRoot?.coordinates?.isAttached != true || inner?.isAttached != true || outer?.isAttached != true) return false
    val id = ctx.slide.id
    return when (val segment = ctx.clock.segment) {
        is DocSegment.Rest -> segment.slideId == id
        is DocSegment.AtStart -> segment.slideId == id
        is DocSegment.Beat -> segment.slideId == id
        is DocSegment.Entrance -> segment.slideId == id
        is DocSegment.Cross -> segment.fromSlideId == id || segment.toSlideId == id
    }
}

/** The slide's own layer during a slide transition, else `null`. */
private fun StagePickSlide.composition(): SlideLayerComposition? {
    val cross = cross ?: return null
    val both = cross.evaluateComposition(ctx.clock, ctx.stageSize)
    return when (ctx.slide.id) {
        cross.fromSlide.id -> both.slideA
        cross.toSlide.id -> both.slideB
        else -> null
    }
}

/** Reads one slide, in the coordinates and layer states that its last frame was drawn with. */
private class StagePickSlideReader(private val slide: StagePickSlide, private val root: LayoutCoordinates) {

    private val slideLayer = slide.composition()

    fun elementsAt(point: Offset): List<StagePickElement> {
        if (!slideShows(point)) return emptyList()
        return drawOrder(point).asReversed()
            .filter { it.drawsSomething() && isVisible(it) && covers(it, point) && clipsShow(it, point) }
            .map { describe(it, if (paintsAt(it, point)) StagePickMatch.Paint else StagePickMatch.Frame) }
    }

    fun hasLoupeAt(point: Offset): Boolean = slideShows(point) && drawOrder(point).any {
        it.kind == NodeKind.Loupe && isVisible(it) && lensCovers(it, point) && clipsShow(it, point)
    }

    /** The layout box of a loupe is its whole container, so only the lens it drew counts. */
    private fun lensCovers(node: StagePickNode, point: Offset): Boolean {
        val lens = slide.lenses[node.desc.rawNode.id]?.takeIf { it.coordinates.isAttached } ?: return false
        val box = Rect(Offset.Zero, lens.coordinates.size.toSize())
        val local = DrawnQuad(box) { toStage(node, lens.coordinates, it) }.toLocal(point) ?: return false
        return lens.outline.asSkiaPath().contains(local.x, local.y)
    }

    /**
     * The elements of the slide, from the bottom to the top at [point]. A later element is drawn over an
     * earlier one. Children are drawn over their container, but under its solid border.
     */
    private fun drawOrder(point: Offset): List<StagePickNode> = buildList {
        fun walk(nodes: List<NodeSpec>) {
            for (spec in nodes) {
                val node = slide.nodes[spec.id]?.takeIf { it.isPlaced }
                val borderIsOnTop = node != null && spec.children.isNotEmpty() && borderPaintsAt(node, point)
                if (node != null && !borderIsOnTop) add(node)
                walk(spec.children)
                if (node != null && borderIsOnTop) add(node)
            }
        }
        walk(slide.ctx.slide.nodes)
    }

    private val StagePickNode.isPlaced: Boolean
        get() = listOf(placed, transformed, drawn).all { it?.isAttached == true }

    private val StagePickNode.kind: NodeKind? get() = desc.settledNode.kind

    private val StagePickNode.eval: EvaluatedNodeFrame get() = evalProvider()

    private val StagePickNode.size: Size get() = drawn!!.size.toSize()

    /** The layer that the builds move. A loupe has none: its builds move only its lens. */
    private val StagePickNode.buildLayer: LayerState
        get() = if (kind == NodeKind.Loupe) LayerState.Identity else eval.layerState

    private val StagePickNode.surface: SurfaceSpec?
        get() = eval.resolvedNode.let { it.stack ?: it.row ?: it.column }?.surface

    /** Whether the solid border of a container is at [point]. It is drawn inside the edge of the container. */
    private fun borderPaintsAt(node: StagePickNode, point: Offset): Boolean {
        val surface = node.surface ?: return false
        val stroke = surface.stroke?.takeIf { it.width > 0.0 && it.dash.isNullOrEmpty() && shows(it.color) } ?: return false
        val frame = Rect(Offset.Zero, node.size)
        val local = quadOf(node, frame).toLocal(point) ?: return false
        val radius = surface.drawnCornerRadius(node.size)
        if (!frame.holds(local) || (radius > 0f && !RoundRect(frame, CornerRadius(radius)).contains(local))) return false
        val width = stroke.width.toFloat()
        if (frame.width <= width * 2f || frame.height <= width * 2f) return true
        return !RoundRect(frame.deflate(width), CornerRadius((radius - width).coerceAtLeast(0f))).contains(local)
    }

    private fun containerOf(node: StagePickNode): StagePickNode? = node.parentId?.let { slide.nodes[it] }

    /** The element, then its containers from the inside out. */
    private fun chain(node: StagePickNode): List<StagePickNode> = generateSequence(node, ::containerOf).toList()

    // What is drawn at all

    private val colors: DocumentColorResolver get() = slide.ctx.colorResolver

    /**
     * False only when the element surely paints nothing. A container without a surface draws nothing
     * itself, and a loupe draws only what is in it.
     */
    private fun StagePickNode.drawsSomething(): Boolean = when (kind) {
        null, NodeKind.Loupe -> false
        NodeKind.Stack, NodeKind.Row, NodeKind.Column -> surface?.let { paints(it.fill, it.stroke) } == true
        // A line draws only its stroke.
        NodeKind.Shape -> eval.resolvedNode.shape?.let { paints(it.fill.takeIf { _ -> it.geometry != ShapeGeometry.Line }, it.effectiveStroke) } == true
        NodeKind.Connector -> connectorColor(eval.resolvedNode.connector?.stroke).alpha > 0f
        NodeKind.Text -> textPaints(this)
        NodeKind.Image -> eval.resolvedNode.image?.let(::imagePaints) == true
        NodeKind.Table -> eval.resolvedNode.table?.let { tablePaints(it) || it.blend?.change?.from?.let(::tablePaints) == true } == true
        NodeKind.Mark -> eval.resolvedNode.mark?.let { MarkLook(it, colors) }?.let { it.style != null && it.opacity * it.color.alpha > 0f } == true
        else -> true
    }

    /** As the renderer picks it: a connector without a colour has the accent. */
    private fun connectorColor(stroke: StrokeSpec?): Color =
        colors.resolve(stroke?.color, colors.resolveToken("accent") ?: colors.baseTheme.colors.accent)

    private fun shows(color: String): Boolean = colors.resolve(color, Color.Transparent).alpha > 0f

    private fun paints(fill: Fill?, stroke: StrokeSpec?): Boolean = (stroke != null && stroke.width > 0.0 && shows(stroke.color)) || when (fill) {
        null -> false
        is Fill.Solid -> shows(fill.color)
        is Fill.Gradient -> fill.gradient.stops.any { shows(it.color) }
        is Fill.Image -> fill.image.tint?.let(colors::resolveOrNull)?.alpha != 0f
    }

    private fun tablePaints(table: TablePayload): Boolean {
        val rows = table.rows.indices
        val columns = 0 until table.columnCount
        if (rows.isEmpty() || columns.isEmpty()) return false
        val look = tableLook(table, slide.ctx.theme, colors, Density(1f))
        val headerRows = table.headerRows.coerceIn(0, table.rows.size)
        // As the table draws them: a line under each row but the last, and one after the header columns.
        val hasLines = table.rows.size > 1 || table.headerColumns in 1 until table.columnCount
        if (hasLines && look.line.alpha > 0f) return true
        return rows.any { row ->
            val banded = table.banded && row >= headerRows && (row - headerRows) % 2 == 1
            columns.any { column ->
                val header = table.isHeader(row, column)
                val fillShows = if (header) look.headerFill.alpha > 0f else banded && look.bandFill.alpha > 0f
                val ink = if (header) look.headerText.color else look.text.color
                fillShows || (ink.alpha > 0f && table.cell(row, column).isNotBlank())
            }
        }
    }

    /** A transparent tint leaves nothing of an image. A placeholder without the tint shows when the file is missing. */
    private fun imagePaints(image: ImagePayload): Boolean = image.tint?.let(colors::resolveOrNull)?.alpha != 0f ||
        loadDocumentImagePainter(slide.ctx.document.id, image.src, slide.ctx.config.assetsRootDir) == null

    private fun textPaints(node: StagePickNode): Boolean {
        val text = node.eval.resolvedNode.text ?: return false
        if (text.surface?.let { paints(it.fill, it.stroke) } == true) return true
        // A build can give the letters another text or another colour.
        val state = node.eval.textState
        if ((state != null && state !is DocumentTextRenderState.Rest) || node.eval.contentEffect != null) return true
        val ownColor = text.color ?: colors.themeSpec?.typography?.forStyle(text.style)?.color
        val inkShows = ownColor?.let(colors::resolveOrNull)?.alpha != 0f
        val runs = when (val value = text.value) {
            is RichTextValue.Plain -> listOf(TextRun(value.text))
            is RichTextValue.Runs -> value.runs
        }
        return runs.any { run ->
            val hasInk = run.text.isNotBlank() || (run.text.isNotEmpty() && (run.underline == true || run.strike == true))
            val runShows = run.color?.let(colors::resolveOrNull)?.let { it.alpha > 0f } ?: inkShows
            (hasInk && runShows) || (run.text.isNotEmpty() && run.background?.let(::shows) == true)
        }
    }

    /** Whether [node], which covers [point], surely paints there. */
    private fun paintsAt(node: StagePickNode, point: Offset): Boolean {
        // A shader, a ripple or a `repeat` without its original can leave any point empty.
        val altered = slideLayer?.layer?.distortion != null || chain(node).any {
            val layer = it.eval.layerState
            it.eval.contentEffect != null || layer.distortion != null || layer.repeat != null || it.desc.settledNode.repeat?.original == false
        }
        if (altered) return false
        val resolved = node.eval.resolvedNode
        return when (node.kind) {
            NodeKind.Connector -> resolved.connector?.effectiveStroke?.dash.isNullOrEmpty()
            NodeKind.Stack, NodeKind.Row, NodeKind.Column -> node.surface?.fill.paintsEverywhere() || borderPaintsAt(node, point)
            NodeKind.Shape -> {
                val shape = resolved.shape ?: return false
                // While an outline is drawn in, the fill comes late.
                val isWhole = node.eval.pathTrim?.let { it.visibleFraction >= 1f && it.alpha > 0f } != false
                if (shape.geometry != ShapeGeometry.Rect || !isWhole || !shape.fill.paintsEverywhere()) return false
                val radius = (shape.cornerRadius ?: 0.0).toFloat().coerceIn(0f, node.size.minDimension / 2f)
                val local = quadOf(node).toLocal(point) ?: return false
                RoundRect(Rect(Offset.Zero, node.size), CornerRadius(radius)).contains(local)
            }
            else -> false
        }
    }

    private fun Fill?.paintsEverywhere(): Boolean = when (this) {
        is Fill.Solid -> shows(color)
        is Fill.Gradient -> gradient.stops.isNotEmpty() && gradient.stops.all { shows(it.color) }
        is Fill.Image, null -> false
    }

    private fun isVisible(node: StagePickNode): Boolean = ownOpacityOf(node) > MIN_VISIBLE_ALPHA

    /** The opacity of what [node] draws itself, without its children. */
    private fun ownOpacityOf(node: StagePickNode): Float = opacityOf(node) * when (node.kind) {
        // While a build plays by child, the surface fades apart from the children.
        NodeKind.Stack, NodeKind.Row, NodeKind.Column -> if (node.desc.surfaceFollowsPieces) node.eval.surfaceAlpha.coerceIn(0f, 1f) else 1f
        // The pieces of a text fade one by one. At 0, the first one has not come yet, or the last one has gone.
        NodeKind.Text -> if (node.eval.surfaceAlpha <= 0f) 0f else 1f
        else -> 1f
    }

    /** The opacity that [node] gives to all it holds, with that of its containers and its slide. */
    private fun opacityOf(node: StagePickNode): Float {
        var alpha = slideLayer?.layer?.alpha?.coerceIn(0f, 1f) ?: 1f
        for (part in chain(node)) {
            val eval = part.eval
            alpha *= eval.resolvedNode.opacity.toFloat().coerceIn(0f, 1f)
            // What is in a loupe draws before the lens enters too.
            if (part.kind != NodeKind.Loupe) {
                alpha *= if (!eval.isOnStage || eval.isEffectivelyHidden) 0f else eval.layerState.alpha.coerceIn(0f, 1f)
                eval.contentEffect?.let { alpha *= opacityUnder(it) }
                eval.containerContentEffect?.let { alpha *= opacityUnder(it) }
            }
        }
        return alpha
    }

    /** A shader effect shows nothing before it enters and after it exits. In between, its shader decides for each pixel. */
    private fun opacityUnder(effect: ContentEffectInvocation): Float {
        val progress = effect.progress.coerceIn(0f, 1f)
        return when {
            slide.ctx.reducedMotion -> LayerEffects.evaluateDissolve(effect.kind, progress).alpha.coerceIn(0f, 1f)
            effect.kind == EffectBuildKind.Enter && progress <= 0f -> 0f
            effect.kind == EffectBuildKind.Exit && progress >= 1f -> 0f
            else -> 1f
        }
    }

    // Where it is drawn

    /**
     * Where [local], a point in [from], is drawn on the stage. [inside] is the innermost element whose
     * build layer holds [from]. The layouts know every transform except a build's 3D perspective,
     * which is applied while drawing.
     */
    private fun toStage(inside: StagePickNode?, from: LayoutCoordinates, local: Offset): Offset {
        var coordinates = from
        var position = local
        var node = inside
        while (node != null) {
            val layer = node.buildLayer
            val perspective = layer.perspective
            if (perspective != null) {
                val drawn = node.drawn!!
                val pivot = Offset(drawn.size.width * layer.transformOrigin.pivotFractionX, drawn.size.height * layer.transformOrigin.pivotFractionY)
                position = perspective.homography(0f, 0f).project(drawn.localPositionOf(coordinates, position) - pivot) + pivot
                coordinates = drawn
            }
            node = containerOf(node)
        }
        return root.localPositionOf(coordinates, position)
    }

    /**
     * The box the element draws in, in its own coordinates: its layout box, with the outer half of a
     * shape's stroke. A straight line can have a box with no height or no width.
     */
    private fun drawBox(node: StagePickNode): Rect {
        val size = node.contentExtent?.size ?: node.size
        val stroke = node.eval.resolvedNode.shape?.effectiveStroke?.width?.toFloat() ?: 0f
        val margin = if (size.width <= 0f || size.height <= 0f) maxOf(stroke / 2f, 0.5f) else stroke / 2f
        return Rect(-margin, -margin, size.width + margin, size.height + margin)
    }

    private fun quadOf(node: StagePickNode, box: Rect = drawBox(node)): DrawnQuad =
        DrawnQuad(box) { toStage(node, node.drawn!!, it) }

    private fun covers(node: StagePickNode, point: Offset): Boolean {
        if (node.kind == NodeKind.Connector) return lineCovers(node, point)
        val box = drawBox(node)
        return quadOf(node, box).toLocal(point)?.let { box.holds(it) && isDrawnIn(node, it) } == true
    }

    /** The layout box of a connector is its whole container, so only its line counts. */
    private fun lineCovers(node: StagePickNode, point: Offset): Boolean {
        val line = slide.lines[node.desc.rawNode.id]?.invoke() ?: return false
        // The box only gives the way back from the stage, so it needs a size even when the container has none.
        val quad = quadOf(node, Rect(0f, 0f, node.size.width.coerceAtLeast(1f), node.size.height.coerceAtLeast(1f)))
        val area = Rect(point, 0.5f)
        val corners = listOf(area.topLeft, area.topRight, area.bottomRight, area.bottomLeft).map { quad.toLocal(it) ?: return false }
        return line.touches(boundsOf(corners))
    }

    /** A shape without a stroke that is drawn in or out shows its fill from one side to the other. */
    private fun isDrawnIn(node: StagePickNode, local: Offset): Boolean {
        val shape = node.eval.resolvedNode.shape ?: return true
        val trim = node.eval.pathTrim ?: return true
        if (shape.effectiveStroke?.let { it.width > 0.0 } == true) return true
        val size = node.size
        val share = if (size.height > size.width * 1.5f) local.y / size.height else local.x / size.width
        return share >= trim.startFraction && share <= trim.endFraction
    }

    // Clips

    private fun slideShows(point: Offset): Boolean {
        val layer = slideLayer ?: return true
        if (!layer.visible) return false
        val outer = slide.outer!!
        val inner = slide.inner!!
        val stage = Rect(Offset.Zero, inner.size.toSize())
        val outside = DrawnQuad(stage) { root.localPositionOf(outer, it) }.toLocal(point)
        val inside = DrawnQuad(stage) { root.localPositionOf(inner, it) }.toLocal(point)
        return layer.layer.clip.shows(stage.size, NodeVisualOverflow.None, outside, inside) && inside != null && stage.holds(inside)
    }

    /** Whether no clip of the element or of a container hides [point]. */
    private fun clipsShow(node: StagePickNode, point: Offset): Boolean = chain(node).all { part ->
        val size = part.size
        val clip = part.buildLayer.clip
        val settled = part.desc.settledNode
        val clipsToFrame = settled.let { it.stack ?: it.row ?: it.column }?.clip == true
        val radius = part.surface?.drawnCornerRadius(size) ?: 0f
        if (clip == EffectClip.None && !clipsToFrame && radius <= 0f) return@all true

        val box = drawBox(part)
        val inside = quadOf(part, box).toLocal(point) ?: return@all false
        if (clip != EffectClip.None) {
            val outside = DrawnQuad(box) { toStage(containerOf(part), part.transformed!!, it) }.toLocal(point)
            val overflow = NodeVisualOverflow.acrossBuilds(part.desc.rawNode, settled, slide.ctx.textReach)
            if (!clip.shows(size, overflow, outside, inside)) return@all false
        }
        val frame = Rect(Offset.Zero, size)
        when {
            radius > 0f -> RoundRect(frame, CornerRadius(radius)).contains(inside)
            clipsToFrame -> frame.holds(inside)
            else -> true
        }
    }

    // The answer

    private fun describe(node: StagePickNode, match: StagePickMatch): StagePickElement {
        val raw = node.desc.rawNode
        val chain = chain(node)
        val frame = frameAtRest(node)
        val isConnector = node.kind == NodeKind.Connector
        return StagePickElement(
            id = raw.id,
            kind = node.kind?.payloadKey.orEmpty(),
            match = match,
            slideId = slide.ctx.slide.id,
            containers = chain.drop(1).map { it.desc.rawNode.id }.reversed(),
            frame = if (isConnector) null else frame.toPickFrame(),
            drawn = if (isConnector) null else quadOf(node, Rect(Offset.Zero, node.contentExtent?.size ?: node.size)).bounds().toPickFrame(),
            transform = transformOf(node, frame),
            opacity = ownOpacityOf(node).toDouble().rounded(3),
            builds = chain.flatMap { buildsPlayingOn(it) },
        )
    }

    /** The layout place, without transforms. While a change plays, the place it goes to. */
    private fun frameAtRest(node: StagePickNode): Rect {
        val container = containerOf(node)
        val within = container?.drawn ?: slide.inner!!
        val origin = within.localPositionOf(node.placed!!, Offset.Zero) + (container?.let { frameAtRest(it).topLeft } ?: Offset.Zero)
        val live = node.eval.resolvedNode.frame
        val rest = if (node.desc.hasBeatChangeBuild) slide.ctx.resolveNodeAtBeat(node.desc.rawNode, slide.ctx.beatIndex).frame else live
        fun moved(restValue: Double?, liveValue: Double?): Float =
            if (restValue == null || liveValue == null) 0f else (restValue - liveValue).toFloat()
        return Rect(
            origin + Offset(moved(rest?.x, live?.x), moved(rest?.y, live?.y)),
            Size(node.size.width + moved(rest?.w, live?.w), node.size.height + moved(rest?.h, live?.h)),
        )
    }

    private fun transformOf(node: StagePickNode, frame: Rect): StagePickTransform {
        val quad = quadOf(node)
        val shift = toStage(node, node.drawn!!, node.size.center) - frame.center
        val flat = quad.flatTransform()?.decompose()
        return StagePickTransform(
            translateX = shift.x.toDouble().rounded(2),
            translateY = shift.y.toDouble().rounded(2),
            scaleX = flat?.scaleX?.rounded(3),
            scaleY = flat?.scaleY?.rounded(3),
            rotation = flat?.rotationDeg?.rounded(2),
            corners = if (flat != null) null else quad.corners.map { listOf(it.x.toDouble().rounded(2), it.y.toDouble().rounded(2)) },
        )
    }

    private fun buildsPlayingOn(node: StagePickNode): List<StagePickBuild> {
        val ctx = slide.ctx
        val clock = ctx.clock
        val raw = node.desc.rawNode
        val playing = buildsIn(ctx.segmentPlan, clock.t, node) { true }
        val held = ctx.heldLoopProvider() ?: return playing
        val beat = heldLoopBeat(ctx.slide, clock.segment) ?: return playing
        val loops = heldLoopBuilds(raw, beat, held, ctx.reducedMotion).mapTo(HashSet()) { it.first }
        // A loop goes on after the end of its track, for as long as the beat is held.
        return playing + buildsIn(held.plan, held.timeMs, node, untilEnd = false) { it in loops }
    }

    private fun buildsIn(
        plan: SegmentPlan,
        timeMs: Float,
        node: StagePickNode,
        untilEnd: Boolean = true,
        accepts: (buildIndex: Int) -> Boolean,
    ): List<StagePickBuild> = plan.tracks.mapNotNull { track ->
        val raw = node.desc.rawNode
        val index = track.buildIndex
        if (track.nodeId != raw.id || index == null || !accepts(index)) return@mapNotNull null
        if (timeMs < track.startMs || (untilEnd && timeMs >= track.endMs)) return@mapNotNull null
        val build = raw.builds.getOrNull(index) ?: return@mapNotNull null
        val (kind, effect) = when (track.kind) {
            TrackKind.Enter -> "enter" to (build as? Build.Enter)?.effect
            TrackKind.Exit -> "exit" to (build as? Build.Exit)?.effect
            TrackKind.Emphasis -> "emphasis" to (build as? Build.Emphasis)?.effect
            TrackKind.Change -> "change" to null
            else -> return@mapNotNull null
        }
        val progress = track.progressFor(timeMs, 0, track.durationMs, slide.ctx.reducedMotion)
        StagePickBuild(raw.id, kind, effect, build.beat, progress.toDouble().rounded(3))
    }
}

/**
 * The four stage points at which the corners of [box] are drawn, and the way back from the stage. The
 * way back is computed from the corners, because the inverse of a layout's 3D turn is not exact.
 */
private class DrawnQuad(private val box: Rect, toStage: (Offset) -> Offset) {
    /** Top left, top right, bottom right, bottom left. */
    val corners: List<Offset> = listOf(box.topLeft, box.topRight, box.bottomRight, box.bottomLeft).map(toStage)

    fun bounds(): Rect = boundsOf(corners)

    /** The transform when the box is still a parallelogram, or `null` after a 3D turn. */
    fun flatTransform(): Affine2D? {
        val (topLeft, topRight, bottomRight, bottomLeft) = corners
        if (box.width <= 0f || box.height <= 0f) return null
        if (((topLeft + bottomRight) - (topRight + bottomLeft)).getDistance() > 0.25f) return null
        return Affine2D(
            a = (topRight.x - topLeft.x).toDouble() / box.width,
            b = (topRight.y - topLeft.y).toDouble() / box.width,
            c = (bottomLeft.x - topLeft.x).toDouble() / box.height,
            d = (bottomLeft.y - topLeft.y).toDouble() / box.height,
        )
    }

    /** The point in the coordinates of [box] that is drawn at [point], or `null` when the box is drawn edge-on. */
    fun toLocal(point: Offset): Offset? {
        // The projective map of the unit square onto the corners, then its inverse at the point.
        val x = corners.map { it.x.toDouble() }
        val y = corners.map { it.y.toDouble() }
        val dx1 = x[1] - x[2]
        val dx2 = x[3] - x[2]
        val dy1 = y[1] - y[2]
        val dy2 = y[3] - y[2]
        val sx = x[0] - x[1] + x[2] - x[3]
        val sy = y[0] - y[1] + y[2] - y[3]
        val area = dx1 * dy2 - dx2 * dy1
        if (!area.isFinite() || area == 0.0) return null
        val g = (sx * dy2 - dx2 * sy) / area
        val h = (dx1 * sy - sx * dy1) / area
        val a = x[1] - x[0] + g * x[1]
        val b = x[3] - x[0] + h * x[3]
        val d = y[1] - y[0] + g * y[1]
        val e = y[3] - y[0] + h * y[3]
        val px = point.x.toDouble()
        val py = point.y.toDouble()
        val u = (e - y[0] * h) * px + (x[0] * h - b) * py + (b * y[0] - x[0] * e)
        val v = (y[0] * g - d) * px + (a - x[0] * g) * py + (x[0] * d - a * y[0])
        val w = (d * h - e * g) * px + (b * g - a * h) * py + (a * e - b * d)
        if (w == 0.0) return null
        val local = Offset((box.left + u / w * box.width).toFloat(), (box.top + v / w * box.height).toFloat())
        return local.takeIf { it.x.isFinite() && it.y.isFinite() }
    }
}

private fun boundsOf(points: List<Offset>): Rect = Rect(
    left = points.minOf { it.x },
    top = points.minOf { it.y },
    right = points.maxOf { it.x },
    bottom = points.maxOf { it.y },
)

/** Whether this clip shows a point that is at [outside] before the clipped layer's own transform and at [inside] after it. */
private fun EffectClip.shows(size: Size, overflow: NodeVisualOverflow, outside: Offset?, inside: Offset?): Boolean {
    val rest = restBounds
    if (rest != null) {
        val bounds = Rect(-rest.padLeft, -rest.padTop, size.width + rest.padRight, size.height + rest.padBottom)
        if (outside == null || !bounds.holds(outside)) return false
    }
    return shapes.all { shape ->
        inside != null && LayerEffects.buildClipPath(size, shape, overflow.px, overflow.reachPx).asSkiaPath().contains(inside.x, inside.y)
    }
}

/** Like `contains`, with both edges, and with room for the rounding of the way back from the stage. */
private fun Rect.holds(point: Offset): Boolean = inflate(EDGE_TOLERANCE).contains(point)

private const val EDGE_TOLERANCE = 0.01f

/** Applies this row-major 3×3 projective matrix. */
private fun FloatArray.project(point: Offset): Offset {
    val w = this[6] * point.x + this[7] * point.y + this[8]
    return Offset(
        (this[0] * point.x + this[1] * point.y + this[2]) / w,
        (this[3] * point.x + this[4] * point.y + this[5]) / w,
    )
}

private fun Rect.toPickFrame(): StagePickFrame = StagePickFrame(
    x = left.toDouble().rounded(2),
    y = top.toDouble().rounded(2),
    w = width.toDouble().rounded(2),
    h = height.toDouble().rounded(2),
)

private fun Double.rounded(digits: Int): Double {
    if (!isFinite()) return 0.0
    val unit = 10.0.pow(digits)
    return (this * unit).roundToLong() / unit
}
