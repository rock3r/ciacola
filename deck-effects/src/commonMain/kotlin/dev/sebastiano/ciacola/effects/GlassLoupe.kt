package dev.sebastiano.ciacola.effects

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.modifier.modifierLocalOf
import androidx.compose.ui.modifier.ModifierLocalMap
import androidx.compose.ui.modifier.ModifierLocalModifierNode
import androidx.compose.ui.modifier.modifierLocalMapOf
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import dev.bnorm.storyboard.layout.decorated.DecoratedContainer
import dev.bnorm.storyboard.layout.decorated.Decoration
import dev.bnorm.storyboard.layout.decorated.DecorationLayout
import dev.bnorm.storyboard.layout.decorated.DecorationScope
import dev.sebastiano.ciacola.inspector.LocalStageRootCoordinates
import dev.sebastiano.ciacola.inspector.ModifierLocalStageAlpha
import dev.sebastiano.ciacola.inspector.StageRootCoordinatesHolder
import dev.sebastiano.ciacola.theme.LocalDeckTheme
import dev.sebastiano.ciacola.theme.LoupeStyle
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** Lens outline of a glass loupe. */
enum class GlassLoupeShape { Circle, RoundedRect }

/** How bitmaps are sampled inside a glass lens (the slide outside the lens is never affected). */
enum class GlassLoupeBitmapSampling { Smooth, Nearest }

/**
 * Resolved geometry of one glass-loupe frame in the loupe stage's local pixels.
 *
 * The lens is centred on [anchor], and the content under it is the slide replayed under
 * `translate(anchor) · scale(zoom) · translate(-anchor)`, so the anchor never moves on screen.
 */
@Immutable
data class GlassLoupeGeometry(
    val anchor: Offset,
    val lensRect: Rect,
    val cornerRadiusPx: Float,
    val shape: GlassLoupeShape,
    val zoom: Float,
) {
    /** Maps a point of the unmagnified slide to where the lens shows it. */
    fun magnify(point: Offset): Offset = anchor + (point - anchor) * zoom

    /** Lens outline as a path. */
    fun lensPath(): Path = Path().apply {
        when (shape) {
            GlassLoupeShape.Circle -> addOval(lensRect)
            GlassLoupeShape.RoundedRect -> addRoundRect(
                RoundRect(lensRect, CornerRadius(cornerRadiusPx, cornerRadiusPx)),
            )
        }
    }
}

/** Lowest zoom a glass lens renders at: below this the lens would show more than its footprint. */
const val GLASS_LOUPE_MIN_ZOOM: Float = 0.25f

/**
 * Pure glass-loupe geometry: a lens [widthPx] wide (the diameter of a circle; a rounded rect is
 * `widthPx / aspectRatio` tall) centred on [anchor], with [zoom] clamped into
 * [[GLASS_LOUPE_MIN_ZOOM], [maxZoom]].
 */
fun computeGlassLoupeGeometry(
    anchor: Offset,
    widthPx: Float,
    shape: GlassLoupeShape,
    aspectRatio: Float,
    cornerRadiusPx: Float,
    zoom: Float,
    maxZoom: Float,
): GlassLoupeGeometry {
    val width = widthPx.coerceAtLeast(0f)
    val height = when (shape) {
        GlassLoupeShape.Circle -> width
        GlassLoupeShape.RoundedRect -> if (aspectRatio > 0f) width / aspectRatio else width
    }
    val rect = Rect(anchor.x - width / 2f, anchor.y - height / 2f, anchor.x + width / 2f, anchor.y + height / 2f)
    val ceiling = maxZoom.coerceAtLeast(GLASS_LOUPE_MIN_ZOOM)
    return GlassLoupeGeometry(
        anchor = anchor,
        lensRect = rect,
        cornerRadiusPx = cornerRadiusPx.coerceIn(0f, minOf(width, height) / 2f),
        shape = shape,
        zoom = zoom.coerceIn(GLASS_LOUPE_MIN_ZOOM, ceiling),
    )
}

/** Optional test observer notified whenever [GlassLoupeStage] draws a lens. */
val LocalGlassLoupeGeometryObserver = compositionLocalOf<((GlassLoupeGeometry) -> Unit)?> { null }

/**
 * Bitmaps drawn inside a glass loupe that uses [GlassLoupeBitmapSampling.Nearest].
 *
 * The sampling of a `drawImage` call is baked into the recorded slide layer, so the lens cannot
 * change it on replay. Instead each bitmap source under the loupe registers here, and the lens
 * re-issues those draws with nearest-neighbour sampling over its magnified replay. The slide
 * outside the lens keeps its normal sampling.
 */
@Stable
class LoupeBitmapRegistry {
    internal class Entry {
        var bitmap: ImageBitmap? by mutableStateOf(null)
        var contentScale: ContentScale by mutableStateOf(ContentScale.Fit)
        var alignment: Alignment by mutableStateOf(Alignment.Center)
        var colorFilter: ColorFilter? by mutableStateOf(null)
        var coordinates: LayoutCoordinates? = null
        var alpha: () -> Float = { 1f }

        /** Clipping ancestors, outermost first, so the nearest redraw shows exactly what the slide shows. */
        var clipsProvider: () -> List<LoupeClip> = NoLoupeClips
        val clips: List<LoupeClip> get() = clipsProvider()
    }

    // Plain collections, deliberately not snapshot state: sources register when their node attaches,
    // which runs before the first draw, and a source's own bitmap is state (so a new animation
    // frame redraws the lens). Writing state from registration or placement would schedule extra
    // frames for nothing.
    private val entries = LinkedHashSet<Entry>()

    internal fun add(entry: Entry) {
        entries.add(entry)
    }

    internal fun remove(entry: Entry) {
        entries.remove(entry)
    }

    internal fun snapshot(): List<Entry> = entries.toList()

    /** Number of registered bitmap sources (for tests). */
    val size: Int get() = entries.size
}

/** A clipping ancestor of a bitmap source: its coordinates (set on placement) and clip shape. */
class LoupeClip internal constructor(internal val shape: Shape) {
    internal var coordinates: LayoutCoordinates? = null
}

private val NoLoupeClips: () -> List<LoupeClip> = { emptyList() }

/**
 * Clipping ancestors seen by descendants, outermost first. The value is a function, so a reader
 * always gets the chain as it is now, even after an ancestor boundary comes or goes.
 */
internal val ModifierLocalLoupeClips = modifierLocalOf { NoLoupeClips }

/**
 * Marks this node as clipping its content to [shape] for nearest-sampling loupes. Put it right
 * before the matching `clip` / `clipToBounds`; it draws nothing itself.
 */
fun Modifier.loupeClipBoundary(shape: Shape = RectangleShape): Modifier = this then LoupeClipBoundaryElement(shape)

private data class LoupeClipBoundaryElement(private val shape: Shape) : ModifierNodeElement<LoupeClipBoundaryNode>() {
    override fun create() = LoupeClipBoundaryNode(shape)

    override fun update(node: LoupeClipBoundaryNode) {
        node.updateShape(shape)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "loupeClipBoundary"
        properties["shape"] = shape
    }
}

private class LoupeClipBoundaryNode(shape: Shape) :
    Modifier.Node(),
    ModifierLocalModifierNode,
    LayoutAwareModifierNode {
    private var clip = LoupeClip(shape)
    private var parentClips: () -> List<LoupeClip> = NoLoupeClips

    private val chain: () -> List<LoupeClip> = {
        if (isAttached) parentClips = ModifierLocalLoupeClips.current
        parentClips() + clip
    }

    override val providedValues: ModifierLocalMap = modifierLocalMapOf(ModifierLocalLoupeClips to chain)

    override val shouldAutoInvalidate: Boolean get() = false

    fun updateShape(shape: Shape) {
        if (clip.shape == shape) return
        val placedAt = clip.coordinates
        clip = LoupeClip(shape).also { it.coordinates = placedAt }
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        clip.coordinates = coordinates
    }
}

/** Visibility alpha that the document applies through graphics layers, multiplied down the tree. */
internal val ModifierLocalLoupeAlpha = modifierLocalOf<() -> Float> { { 1f } }

/**
 * Tells nearest-sampling loupes that this node draws its content at [alpha] (node opacity, build
 * visibility), so bitmaps below it are redrawn just as visible. It draws nothing itself.
 */
fun Modifier.loupeVisibilityAlpha(alpha: () -> Float): Modifier = this then LoupeVisibilityAlphaElement(alpha)

private class LoupeVisibilityAlphaElement(
    private val alpha: () -> Float,
) : ModifierNodeElement<LoupeVisibilityAlphaNode>() {
    override fun create() = LoupeVisibilityAlphaNode(alpha)

    override fun update(node: LoupeVisibilityAlphaNode) {
        node.alpha = alpha
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "loupeVisibilityAlpha"
    }

    override fun equals(other: Any?): Boolean = other is LoupeVisibilityAlphaElement && other.alpha === alpha

    override fun hashCode(): Int = alpha.hashCode()
}

/**
 * Provides one stable lambda for its whole life. It reads the enclosing provider each time it runs
 * (while attached) and the latest [alpha], so no composition is needed to keep it current.
 */
private class LoupeVisibilityAlphaNode(var alpha: () -> Float) : Modifier.Node(), ModifierLocalModifierNode {
    private var parentAlpha: () -> Float = { 1f }

    private val combined: () -> Float = {
        if (isAttached) parentAlpha = ModifierLocalLoupeAlpha.current
        parentAlpha() * alpha().coerceIn(0f, 1f)
    }

    override val providedValues: ModifierLocalMap = modifierLocalMapOf(ModifierLocalLoupeAlpha to combined)

    override val shouldAutoInvalidate: Boolean get() = false
}

/** Set by a glass loupe with nearest sampling; bitmap sources inside it register themselves. */
val LocalLoupeBitmapRegistry = compositionLocalOf<LoupeBitmapRegistry?> { null }

/**
 * Registers a bitmap drawn by this node (with [contentScale] and [alignment], like `Image`) with
 * the enclosing nearest-sampling glass loupe, if any. A no-op everywhere else.
 */
fun Modifier.loupeBitmapSource(
    bitmap: ImageBitmap?,
    contentScale: ContentScale,
    colorFilter: ColorFilter? = null,
    alignment: Alignment = Alignment.Center,
): Modifier = this then LoupeBitmapSourceElement(bitmap, contentScale, colorFilter, alignment)

private data class LoupeBitmapSourceElement(
    private val bitmap: ImageBitmap?,
    private val contentScale: ContentScale,
    private val colorFilter: ColorFilter?,
    private val alignment: Alignment,
) : ModifierNodeElement<LoupeBitmapSourceNode>() {
    override fun create() = LoupeBitmapSourceNode().also { it.entry.write() }

    override fun update(node: LoupeBitmapSourceNode) {
        node.entry.write()
    }

    private fun LoupeBitmapRegistry.Entry.write() {
        bitmap = this@LoupeBitmapSourceElement.bitmap
        contentScale = this@LoupeBitmapSourceElement.contentScale
        colorFilter = this@LoupeBitmapSourceElement.colorFilter
        alignment = this@LoupeBitmapSourceElement.alignment
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "loupeBitmapSource"
        properties["contentScale"] = contentScale
        properties["alignment"] = alignment
    }
}

/**
 * Keeps one registry entry for its whole life and adds it to the [LocalLoupeBitmapRegistry] in
 * scope (watched, so a new registry takes it over). The entry's alpha and clips read the enclosing
 * modifier locals when a loupe draws, so they need no composition either.
 */
private class LoupeBitmapSourceNode :
    Modifier.Node(),
    CompositionLocalConsumerModifierNode,
    ObserverModifierNode,
    ModifierLocalModifierNode,
    LayoutAwareModifierNode {
    val entry = LoupeBitmapRegistry.Entry()
    private var registry: LoupeBitmapRegistry? = null
    private var stageAlpha: () -> Float = { 1f }
    private var nodeAlpha: () -> Float = { 1f }
    private var clips: () -> List<LoupeClip> = NoLoupeClips

    override val shouldAutoInvalidate: Boolean get() = false

    init {
        entry.alpha = {
            readLocals()
            stageAlpha() * nodeAlpha()
        }
        entry.clipsProvider = {
            readLocals()
            clips()
        }
    }

    private fun readLocals() {
        if (!isAttached) return
        stageAlpha = ModifierLocalStageAlpha.current
        nodeAlpha = ModifierLocalLoupeAlpha.current
        clips = ModifierLocalLoupeClips.current
    }

    override fun onAttach() {
        syncRegistry()
    }

    override fun onObservedReadsChanged() {
        syncRegistry()
    }

    private fun syncRegistry() {
        var next: LoupeBitmapRegistry? = null
        observeReads { next = currentValueOf(LocalLoupeBitmapRegistry) }
        if (next === registry) return
        registry?.remove(entry)
        registry = next
        next?.add(entry)
    }

    override fun onDetach() {
        registry?.remove(entry)
        registry = null
    }

    // Coordinates are read at draw time; a move already redraws the slide and so the lens, so no
    // state is written from placement.
    override fun onPlaced(coordinates: LayoutCoordinates) {
        entry.coordinates = coordinates
    }
}

/**
 * Draws [bitmap] into a box of [size] the way `Image(contentScale, alignment)` does, clipped to
 * the box, with the given [filterQuality].
 */
internal fun DrawScope.drawBitmapLikeImage(
    bitmap: ImageBitmap,
    size: Size,
    contentScale: ContentScale,
    alignment: Alignment,
    colorFilter: ColorFilter?,
    alpha: Float,
    filterQuality: FilterQuality,
) {
    val src = Size(bitmap.width.toFloat(), bitmap.height.toFloat())
    if (src.width <= 0f || src.height <= 0f || size.width <= 0f || size.height <= 0f) return
    val factor = contentScale.computeScaleFactor(src, size)
    val drawn = Size(src.width * factor.scaleX, src.height * factor.scaleY)
    val offset = alignment.align(
        IntSize(drawn.width.roundToInt(), drawn.height.roundToInt()),
        IntSize(size.width.roundToInt(), size.height.roundToInt()),
        LayoutDirection.Ltr,
    )
    clipRect(0f, 0f, size.width, size.height) {
        drawImage(
            image = bitmap,
            srcOffset = IntOffset.Zero,
            srcSize = IntSize(bitmap.width, bitmap.height),
            dstOffset = offset,
            dstSize = IntSize(drawn.width.roundToInt().coerceAtLeast(1), drawn.height.roundToInt().coerceAtLeast(1)),
            alpha = alpha,
            colorFilter = colorFilter,
            filterQuality = filterQuality,
        )
    }
}

/**
 * In-place magnifier: a lens over [targetKey] (or over [anchorInStage]) that shows the slide
 * magnified by **re-rendering**, not by resampling pixels.
 *
 * The slide content is recorded once into a graphics layer. The lens replays that layer under
 * `scale(zoom)` around the anchor, so glyphs and paths rasterise at the zoomed density and stay
 * sharp at every zoom step. Only content that is already pixels (bitmaps) can soften; with
 * [bitmapSampling] = [GlassLoupeBitmapSampling.Nearest] those are redrawn inside the lens with
 * nearest-neighbour sampling.
 *
 * Decorations ([DecorationLayout] overlays) and the lens itself are never magnified.
 *
 * Behind the content the lens shows [LocalGlassLensBackdrop], magnified too, or else the solid
 * [effectiveBackgroundColor]. [lensBackgroundColor] covers both.
 *
 * @param anchorInStage fixed zoom centre in stage (slide) pixels; `null` uses the target's centre.
 * @param anchorShare where the zoom centre is between the target's centre (0) and [anchorInStage]
 *   (1, the default). A lens that gets or loses its anchor moves through the values in between.
 *
 * Every animatable input ([progress], [anchorInStage], [anchorShare], [lensWidth], [zoom], [optics]) is a lambda
 * read at draw time, so emerging, moving, resizing, zooming and melting never recompose.
 *
 * @param optics glass parameters, read at draw time like [zoom]; see [GlassLensOptics].
 * @param emergence how far the glass has risen out of the slide (`emerge`) or sunk back into it
 *   (`melt`), read at draw time; see [glassEmergenceFrame].
 * @param targetMotion reads the state that moves the target by its graphics layers alone, at draw
 *   time. Such a move places nothing again, so without it the lens would stay where it was.
 */
@Composable
fun GlassLoupeStage(
    targetKey: Any,
    progress: () -> Float,
    modifier: Modifier = Modifier,
    anchorInStage: () -> Offset? = { null },
    anchorShare: () -> Float = { 1f },
    lensWidth: () -> Dp = LocalDeckTheme.current.styles.loupe.diameter.let { d -> { d } },
    shape: GlassLoupeShape = GlassLoupeShape.Circle,
    aspectRatio: Float = LocalDeckTheme.current.styles.loupe.glassAspectRatio,
    cornerRadius: Dp = LocalDeckTheme.current.styles.loupe.glassCornerRadius,
    zoom: () -> Float = { 2f },
    maxZoom: Float = LocalDeckTheme.current.styles.loupe.glassMaxZoom,
    bitmapSampling: GlassLoupeBitmapSampling = GlassLoupeBitmapSampling.Smooth,
    lensBackgroundColor: Color = Color.Unspecified,
    optics: () -> GlassLensOptics = LocalDeckTheme.current.styles.loupe.glassOptics().let { resting -> { resting } },
    emergence: () -> GlassLoupeEmergence = { GlassLoupeEmergence.Resting },
    decorations: List<Decoration> = emptyList(),
    shapeProvider: (() -> GlassLoupeShape)? = null,
    aspectRatioProvider: (() -> Float)? = null,
    cornerRadiusProvider: (() -> Dp)? = null,
    maxZoomProvider: (() -> Float)? = null,
    lensBackgroundColorProvider: (() -> Color)? = null,
    targetMotion: () -> Unit = {},
    /** Gets the outline of the lens and the coordinates it is in on each draw, or two `null`s when no lens is drawn. */
    onLens: ((outline: Path?, coordinates: LayoutCoordinates?) -> Unit)? = null,
    content: @Composable DecorationScope.() -> Unit,
) {
    val effectiveBg = effectiveBackgroundColor()
    val rootHolder = LocalStageRootCoordinates.current
    val geometryObserver = LocalGlassLoupeGeometryObserver.current
    val specimenLayer = rememberGraphicsLayer()
    val lensLayer = rememberGraphicsLayer()
    val lensEffects = remember { GlassLensEffectCache() }
    val backdrop = LocalGlassLensBackdrop.current
    val backdropMatrix = remember { Matrix() }
    DisposableEffect(lensEffects) { onDispose { lensEffects.close() } }
    var stageCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var decorated by remember { mutableStateOf<DecoratedContainer?>(null) }
    val bitmapRegistry = remember(bitmapSampling) {
        if (bitmapSampling == GlassLoupeBitmapSampling.Nearest) LoupeBitmapRegistry() else null
    }
    val targetCaptureDecoration = remember { Decoration { container -> decorated = container } }

    Box(modifier = modifier.onPlaced { stageCoords = it }) {
        // Record only the slide content (inside DecorationLayout) so overlays and the lens itself
        // are never magnified.
        DecorationLayout(
            modifier = Modifier.fillMaxSize(),
            decorations = decorations + targetCaptureDecoration,
        ) {
            val decorationScope = this
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        // The background stays out of the recording so the lens fill shows
                        // through wherever the magnified slide is transparent. It is not drawn here
                        // either: the slide draws its own, which can be a gradient or an image.
                        specimenLayer.record {
                            this@drawWithContent.drawContent()
                        }
                        drawLayer(specimenLayer)
                    },
            ) {
                CompositionLocalProvider(LocalLoupeBitmapRegistry provides bitmapRegistry) {
                    with(decorationScope) {
                        content()
                    }
                }
            }
        }

        Canvas(
            Modifier
                .fillMaxSize()
                .testTag("ciacola-glass-loupe")
                // A layer of its own, so a moving lens does not draw the slide again.
                .graphicsLayer {},
        ) {
            onLens?.invoke(null, null)
            val p = progress().coerceIn(0f, 1f)
            if (p <= 0f) return@Canvas
            val fixedAnchor = anchorInStage()?.let { stageToLocal(it, stageCoords, rootHolder) }
            val share = if (fixedAnchor != null) anchorShare().coerceIn(0f, 1f) else 0f
            val anchor = if (fixedAnchor != null && share >= 1f) {
                // The backdrop stays in place while a container moves the lens over it.
                if (backdrop != null) targetMotion()
                fixedAnchor
            } else {
                targetMotion()
                // Zero when the target's clipping parents show nothing of it: there is nothing to magnify.
                val centre = decorated?.getBoundingBox(targetKey)?.takeIf { it != Rect.Zero }?.center
                if (centre != null && fixedAnchor != null) lerp(centre, fixedAnchor, share) else centre ?: fixedAnchor ?: return@Canvas
            }
            val frame = glassEmergenceFrame(emergence())
            val restingZoom = zoom()
            val activeShape = shapeProvider?.invoke() ?: shape
            val activeAspectRatio = aspectRatioProvider?.invoke() ?: aspectRatio
            val activeCornerRadius = cornerRadiusProvider?.invoke() ?: cornerRadius
            val activeMaxZoom = maxZoomProvider?.invoke() ?: maxZoom
            val geometry = computeGlassLoupeGeometry(
                anchor = anchor,
                widthPx = lensWidth().toPx() * frame.widthScale,
                shape = activeShape,
                aspectRatio = activeAspectRatio,
                cornerRadiusPx = activeCornerRadius.toPx() * frame.widthScale,
                zoom = 1f + (restingZoom - 1f) * frame.zoomMix,
                maxZoom = activeMaxZoom,
            )
            if (geometry.lensRect.width <= 0.5f || geometry.lensRect.height <= 0.5f) return@Canvas
            geometryObserver?.invoke(geometry)
            // Flat and unzoomed (an emerge's first frame, a melt's last), the lens would only
            // redraw the slide over itself; skipping it keeps those frames exactly the slide.
            if (frame.zoomMix <= 0f && frame.thicknessScale <= 0f) return@Canvas
            val resting = optics()
            val thickness = resting.thickness * frame.thicknessScale
            val activeLensBg = lensBackgroundColorProvider?.invoke() ?: lensBackgroundColor
            // The same holds at rest for flat 1x glass (lift and thickness 0) whose fill matches
            // the slide background: drawing it could only add rounding noise along its rim. A backdrop
            // is not one colour, so no fill matches it.
            val solidBg = if (backdrop == null) effectiveBg else Color.Unspecified
            if (isGlassLensInvisible(geometry.zoom, thickness, activeLensBg, solidBg)) return@Canvas
            val lensPath = geometry.lensPath()
            onLens?.invoke(lensPath, stageCoords)
            // The lens is recorded into its own layer (lens plus room for the contact shadow) so
            // the glass shader runs on the already-magnified pixels of that region only.
            val margin = GLASS_LENS_SHADOW_MARGIN.toPx()
            val left = floor(geometry.lensRect.left - margin)
            val top = floor(geometry.lensRect.top - margin)
            val origin = Offset(left, top)
            val layerSize = IntSize(
                ceil(geometry.lensRect.right + margin - left).toInt().coerceAtLeast(1),
                ceil(geometry.lensRect.bottom + margin - top).toInt().coerceAtLeast(1),
            )
            // Offscreen even without a glass shader (flat glass), so the cut below clears this
            // layer only, never the slide beneath it.
            lensLayer.compositingStrategy = CompositingStrategy.Offscreen
            // The lens fades in its own layer, which holds all of it. A fade on the canvas would cut
            // off the part of the lens that reaches past the loupe's frame.
            lensLayer.alpha = p
            lensLayer.record(size = layerSize) {
                translate(-origin.x, -origin.y) {
                    // The whole lens view is composed first and cut to the lens shape once, at the
                    // end. Clipping each draw to the anti-aliased outline instead would blend the
                    // background and every layer separately along the rim, leaving a faint seam
                    // there even when the lens shows exactly the slide beneath it.
                    val layerTopLeft = origin
                    val layerArea = layerSize.toSize()
                    drawRect(color = effectiveBg, topLeft = layerTopLeft, size = layerArea)
                    if (backdrop != null) {
                        withTransform({ scale(geometry.zoom, geometry.zoom, pivot = geometry.anchor) }) {
                            drawGlassLensBackdrop(backdrop, stageCoords, backdropMatrix)
                        }
                    }
                    // The fill fades with the zoom, so an emerge starts (and a melt ends) on
                    // exactly the plain slide.
                    if (activeLensBg != Color.Unspecified && frame.zoomMix > 0f) {
                        val fill = activeLensBg.copy(alpha = activeLensBg.alpha * frame.zoomMix)
                        drawRect(color = fill, topLeft = layerTopLeft, size = layerArea)
                    }
                    withTransform({ scale(geometry.zoom, geometry.zoom, pivot = geometry.anchor) }) {
                        drawLayer(specimenLayer)
                        if (bitmapRegistry != null) {
                            // Faded with the zoom too, so a flat lens leaves bitmaps as on the slide.
                            drawRegisteredBitmapsNearest(bitmapRegistry, stageCoords, frame.zoomMix)
                        }
                    }
                    // Everything outside the lens shape is cleared, over the whole layer. A DstIn
                    // draw of the shape would only touch the pixels it covers, so flat glass (no
                    // shader to trim it) would leak magnified content outside.
                    clipPath(lensPath, clipOp = ClipOp.Difference) {
                        drawRect(color = Color.Black, topLeft = layerTopLeft, size = layerArea, blendMode = BlendMode.Clear)
                    }
                }
            }
            lensLayer.renderEffect = lensEffects.effectFor(
                glassLensUniforms(
                    geometry = geometry,
                    layerOrigin = origin,
                    layerSize = layerSize,
                    optics = resting.copy(thickness = thickness),
                    meniscus = frame.meniscus,
                ),
            )
            translate(origin.x, origin.y) {
                drawLayer(lensLayer)
            }
        }
    }
}

/**
 * How far a glass loupe has risen out of the slide or sunk back into it.
 *
 * @param progress 0 is flat on the slide (invisible: no zoom, no glass), 1 is the resting lens.
 * @param melting `true` while sinking back (`melt`), which spreads the lens like a puddle instead of
 *   the overshoot used when it rises (`emerge`).
 */
@Immutable
data class GlassLoupeEmergence(val progress: Float, val melting: Boolean = false) {
    companion object {
        val Resting: GlassLoupeEmergence = GlassLoupeEmergence(1f)
    }
}

/** Per-frame shape of the lens while it emerges or melts; a pure function of [GlassLoupeEmergence]. */
@Immutable
data class GlassEmergenceFrame(
    /** Multiplies the lens width (and corner radius). */
    val widthScale: Float,
    /** 0 shows the slide at 1x, 1 at the resting zoom. */
    val zoomMix: Float,
    /** Multiplies the glass thickness; 0 draws no glass at all. */
    val thicknessScale: Float,
    /** 0 is a crisp edge, 1 a wide liquid meniscus. */
    val meniscus: Float,
)

/**
 * Emerging, the lens starts as a small flat droplet, swells past its size with a little
 * overshoot and settles while the glass thickens and the zoom ramps in. Melting, it spreads a
 * few percent while the glass thins, the zoom eases back to 1x and the rim turns into a wide
 * meniscus. Both ends at progress 0 draw exactly the plain slide, so the builds have no pop.
 */
fun glassEmergenceFrame(emergence: GlassLoupeEmergence): GlassEmergenceFrame {
    val e = emergence.progress.coerceIn(0f, 1f)
    if (e >= 1f) return RestingEmergenceFrame
    val eased = emergenceSmoothstep(e)
    val widthScale = if (emergence.melting) {
        1f + GLASS_MELT_SPREAD * (1f - eased)
    } else {
        GLASS_EMERGE_START_WIDTH + (1f - GLASS_EMERGE_START_WIDTH) * backOut(e)
    }
    return GlassEmergenceFrame(
        widthScale = widthScale,
        zoomMix = eased,
        thicknessScale = emergenceSmoothstep((e / 0.6f).coerceIn(0f, 1f)),
        meniscus = 1f - eased,
    )
}

private val RestingEmergenceFrame = GlassEmergenceFrame(widthScale = 1f, zoomMix = 1f, thicknessScale = 1f, meniscus = 0f)
private const val GLASS_EMERGE_START_WIDTH = 0.55f
private const val GLASS_MELT_SPREAD = 0.07f
private const val GLASS_EMERGE_OVERSHOOT = 1.4f

private fun emergenceSmoothstep(t: Float): Float = t * t * (3f - 2f * t)

private fun backOut(t: Float): Float {
    val u = t - 1f
    return 1f + u * u * ((GLASS_EMERGE_OVERSHOOT + 1f) * u + GLASS_EMERGE_OVERSHOOT)
}

/**
 * Whether a resting glass lens would draw exactly the slide beneath it: unmagnified ([zoom] 1),
 * flat ([thickness] 0, so no refraction, rim or shadow) and with no fill, or a fill matching the
 * slide [background].
 */
internal fun isGlassLensInvisible(zoom: Float, thickness: Float, lensFill: Color, background: Color): Boolean =
    abs(zoom - 1f) < GLASS_IDENTITY_ZOOM_EPSILON &&
        thickness <= 0f &&
        (lensFill == Color.Unspecified || lensFill.alpha <= 0f || lensFill == background)

private const val GLASS_IDENTITY_ZOOM_EPSILON = 1e-4f

/** Room around the lens layer for the contact shadow (its blur plus its drop at full lift). */
internal val GLASS_LENS_SHADOW_MARGIN: Dp = 48.dp

/**
 * Optical parameters of the glass, all deterministic: a pure function of build progress.
 *
 * @param thickness 0 is flat, invisible glass (the lens shows the plain magnified view), 1 is the
 *   resting lens.
 * @param ior index of refraction for edge bending and the Fresnel rim.
 * @param dispersion red/blue channel split at the rim, in pixels.
 * @param lift 0 on the page, 1 fully lifted: spreads and softens the contact shadow.
 */
@Immutable
data class GlassLensOptics(
    val thickness: Float = 1f,
    val ior: Float = 1.5f,
    val dispersion: Float = 2.5f,
    val lift: Float = 0f,
    val shadowStrength: Float = 1f,
    val rimColor: Color = Color.White,
)

/** Flat uniform values for the glass shader; equality decides when the filter is rebuilt. */
@Immutable
internal data class GlassLensUniforms(
    val layerWidth: Int,
    val layerHeight: Int,
    val centerX: Float,
    val centerY: Float,
    val halfWidth: Float,
    val halfHeight: Float,
    val cornerRadius: Float,
    val thickness: Float,
    val ior: Float,
    val dispersion: Float,
    val lift: Float,
    val shadowStrength: Float,
    val rimRed: Float,
    val rimGreen: Float,
    val rimBlue: Float,
    val rimAlpha: Float,
    val meniscus: Float,
)

internal fun glassLensUniforms(
    geometry: GlassLoupeGeometry,
    layerOrigin: Offset,
    layerSize: IntSize,
    optics: GlassLensOptics,
    meniscus: Float = 0f,
): GlassLensUniforms {
    val rect = geometry.lensRect
    val halfW = rect.width / 2f
    val halfH = rect.height / 2f
    return GlassLensUniforms(
        layerWidth = layerSize.width,
        layerHeight = layerSize.height,
        centerX = rect.center.x - layerOrigin.x,
        centerY = rect.center.y - layerOrigin.y,
        halfWidth = halfW,
        halfHeight = halfH,
        cornerRadius = when (geometry.shape) {
            GlassLoupeShape.Circle -> minOf(halfW, halfH)
            GlassLoupeShape.RoundedRect -> geometry.cornerRadiusPx
        },
        thickness = optics.thickness.coerceIn(0f, 1f),
        ior = optics.ior.coerceAtLeast(1f),
        dispersion = optics.dispersion.coerceAtLeast(0f),
        lift = optics.lift.coerceIn(0f, 1f),
        shadowStrength = optics.shadowStrength.coerceIn(0f, 1f),
        rimRed = optics.rimColor.red,
        rimGreen = optics.rimColor.green,
        rimBlue = optics.rimColor.blue,
        rimAlpha = optics.rimColor.alpha,
        meniscus = meniscus.coerceIn(0f, 1f),
    )
}

/**
 * Builds (and caches, keyed by its uniforms) the glass image filter. Returns `null` at zero
 * thickness, so flat glass draws the magnified layer untouched.
 */
internal expect class GlassLensEffectCache() {
    fun effectFor(uniforms: GlassLensUniforms): RenderEffect?
    fun close()
}

private fun DrawScope.drawRegisteredBitmapsNearest(
    registry: LoupeBitmapRegistry,
    stageCoords: LayoutCoordinates?,
    opacity: Float = 1f,
) {
    if (opacity <= 0f) return
    val stage = stageCoords?.takeIf { it.isAttached } ?: return
    val matrix = Matrix()
    for (entry in registry.snapshot()) {
        val bitmap = entry.bitmap ?: continue
        val coords = entry.coordinates?.takeIf { it.isAttached } ?: continue
        val alpha = entry.alpha().coerceIn(0f, 1f) * opacity.coerceAtMost(1f)
        if (alpha <= 0f) continue
        matrix.reset()
        if (runCatching { stage.transformFrom(coords, matrix) }.isFailure) continue
        withAncestorClips(stage, entry.clips) {
            withTransform({ transform(matrix) }) {
                drawBitmapLikeImage(
                    bitmap = bitmap,
                    size = coords.size.toSize(),
                    contentScale = entry.contentScale,
                    alignment = entry.alignment,
                    colorFilter = entry.colorFilter,
                    alpha = alpha,
                    filterQuality = FilterQuality.None,
                )
            }
        }
    }
}

/** The theme's resting glass. */
fun LoupeStyle.glassOptics(): GlassLensOptics = GlassLensOptics(
    thickness = glassThickness,
    ior = glassIor,
    dispersion = glassDispersion,
    shadowStrength = glassShadowStrength,
    rimColor = glassRimColor,
)

/** Applies each clipping ancestor's shape (mapped into the stage) around [block], outermost first. */
private fun DrawScope.withAncestorClips(stage: LayoutCoordinates, clips: List<LoupeClip>, block: DrawScope.() -> Unit) {
    if (clips.isEmpty()) return block()
    val clip = clips.first()
    val coords = clip.coordinates?.takeIf { it.isAttached }
    val m = Matrix()
    if (coords == null || runCatching { stage.transformFrom(coords, m) }.isFailure) {
        return withAncestorClips(stage, clips.drop(1), block)
    }
    val path = Path().apply {
        addOutline(clip.shape.createOutline(coords.size.toSize(), layoutDirection, this@withAncestorClips))
        transform(m)
    }
    clipPath(path) { withAncestorClips(stage, clips.drop(1), block) }
}

/**
 * Maps a point in slide (stage root) coordinates into the loupe stage's local coordinates through
 * every transform in between (scale and rotation included), not only the bounding-box offset.
 */
private fun stageToLocal(point: Offset, local: LayoutCoordinates?, rootHolder: StageRootCoordinatesHolder?): Offset {
    val c = local?.takeIf { it.isAttached } ?: return point
    val root = rootHolder?.coordinates?.takeIf { it.isAttached }
    if (root != null) {
        runCatching { return c.localPositionOf(root, point) }
    }
    return point - (resolveStageBounds(c, rootHolder)?.topLeft ?: Offset.Zero)
}
