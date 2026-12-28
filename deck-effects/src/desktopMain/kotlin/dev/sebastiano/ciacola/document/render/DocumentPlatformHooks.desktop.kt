package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.effects.ConnectorAnchor
import dev.sebastiano.ciacola.effects.connectorAnchorOf
import dev.sebastiano.ciacola.effects.connectorStyleOf
import dev.sebastiano.ciacola.effects.connectorHeadsOf
import dev.sebastiano.ciacola.effects.LocalLoupeBitmapRegistry
import dev.sebastiano.ciacola.effects.loupeBitmapSource
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.IntState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asSkiaPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.ScaleFactor
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import dev.bnorm.storyboard.text.magic.MorphBy as MagicMorphBy
import dev.sebastiano.ciacola.LocalDeckTextRenderer
import dev.sebastiano.ciacola.core.fonts.ClasspathFontResourceLoader
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.HeadStyle
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.LineHeads
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.PieceSchedule
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.Slot
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.document.effectiveStroke
import dev.sebastiano.ciacola.effects.ConnectorRouteBlend
import dev.sebastiano.ciacola.effects.ConnectorStyle
import dev.sebastiano.ciacola.effects.LocalOverlayStageAnchorRegistry
import dev.sebastiano.ciacola.effects.LocalStageAnchorRegistry
import dev.sebastiano.ciacola.effects.buildConnectorPath
import dev.sebastiano.ciacola.effects.connectorBendMarginPx
import dev.sebastiano.ciacola.effects.deckHeadLengthPx
import dev.sebastiano.ciacola.effects.v2.CurveV2
import dev.sebastiano.ciacola.effects.v2.EffectArgs
import dev.sebastiano.ciacola.effects.v2.EffectBuildKind
import dev.sebastiano.ciacola.effects.v2.LayerState
import dev.sebastiano.ciacola.effects.v2.PathTrimState
import dev.sebastiano.ciacola.effects.v2.applyContentEffect
import dev.sebastiano.ciacola.effects.v2.applyContentEffectDynamic
import dev.sebastiano.ciacola.effects.v2.applyLayerState
import dev.sebastiano.ciacola.effects.v2.drawLineDrawPath
import dev.sebastiano.ciacola.inspector.LocalStageDragPreview
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.LocalStageRootCoordinates
import dev.sebastiano.ciacola.inspector.StageDrawnLine
import dev.sebastiano.ciacola.inspector.StageDrawnShape
import dev.sebastiano.ciacola.sim.SvgPathTokens
import dev.sebastiano.ciacola.text.v2.DeckTextRendererV2
import dev.sebastiano.ciacola.text.v2.EffectCallV2
import dev.sebastiano.ciacola.text.v2.MagicTextV2Config
import dev.sebastiano.ciacola.text.v2.MagicTextV2Renderer
import dev.sebastiano.ciacola.text.v2.PartitionGranularity
import dev.sebastiano.ciacola.text.v2.PieceScheduleV2
import dev.sebastiano.ciacola.text.v2.PieceSlotV2
import dev.sebastiano.ciacola.text.v2.StyledTextV2
import dev.sebastiano.ciacola.text.v2.TextContentV2
import dev.sebastiano.ciacola.theme.DeckTheme
import java.io.File
import java.util.Collections
import kotlin.math.abs
import kotlin.math.roundToInt
import org.jetbrains.skia.Path as SkiaPath
import org.jetbrains.skia.PathMeasure as SkiaPathMeasure

private val parsedSvgPathCache: MutableMap<String, SkiaPath> = Collections.synchronizedMap(
    object : LinkedHashMap<String, SkiaPath>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SkiaPath>?): Boolean = size > 128
    },
)

private val sharedMagicTextRenderer: MagicTextV2Renderer = MagicTextV2Renderer()

/** Default `MagicText v2` renderer bound at the application [dev.sebastiano.ciacola.DeckTextRenderer] seam. */
val DefaultMagicTextV2Renderer: MagicTextV2Renderer
    get() = sharedMagicTextRenderer

/** Parses the SVG path data of a shape or a motion path. Throws when it has an unknown command. */
private fun parseSvgPath(pathData: String): Path = PathParser().parsePathString(SvgPathTokens.spaced(pathData)).toPath()

actual fun sampleSvgPathOffset(pathData: String, fraction: Float): Offset {
    if (pathData.isBlank()) return Offset.Zero
    val f = fraction.coerceIn(0f, 1f)
    if (f <= 0f) return Offset.Zero
    val skiaPath = parsedSvgPathCache.getOrPut(pathData) {
        runCatching {
            parseSvgPath(pathData).asSkiaPath()
        }.getOrElse { SkiaPath() }
    }
    if (skiaPath.isEmpty) return Offset.Zero

    return SkiaPathMeasure(skiaPath, false).use { measure ->
        val totalLen = measure.length
        if (totalLen <= 1e-4f) {
            Offset.Zero
        } else {
            val startPt = measure.getPosition(0f) ?: return@use Offset.Zero
            val curPt = measure.getPosition(totalLen * f) ?: return@use Offset.Zero
            Offset(curPt.x - startPt.x, curPt.y - startPt.y)
        }
    }
}

private data class FontResolverCacheKey(
    val declarations: List<DeckFontDeclaration>,
    val fallbackDirPaths: List<String>,
    /** The font files on disk, so that a font file added or replaced later is loaded. */
    val files: List<FontFileStamp?>,
)

private data class FontFileStamp(val path: String, val size: Long, val modifiedMillis: Long)

private object SharedDeckFontResolverCache {
    private const val MAX_ENTRIES = 16
    private val lock = Any()
    private val lru = object : LinkedHashMap<FontResolverCacheKey, DeckFontResolver>(16, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<FontResolverCacheKey, DeckFontResolver>?,
        ): Boolean = size > MAX_ENTRIES
    }

    /**
     * Resolvers being built, so that a second caller for the same key waits for the first one
     * instead of loading and parsing the same font files again. Studio builds the first deck's
     * resolver on a background thread at launch; the UI thread then only waits for what is left.
     */
    private val inFlight = HashMap<FontResolverCacheKey, Lazy<DeckFontResolver>>()

    fun getOrCreate(
        declarations: List<DeckFontDeclaration>,
        fallbackDirs: List<File>,
    ): DeckFontResolver {
        val loader = ClasspathFontResourceLoader(fallbackDirectories = fallbackDirs)
        val key = FontResolverCacheKey(
            declarations = declarations.toList(),
            fallbackDirPaths = fallbackDirs.map { it.absolutePath },
            files = declarations.map { declaration ->
                declaration.src?.let(loader::locateFile)?.let { FontFileStamp(it.path, it.length(), it.lastModified()) }
            },
        )
        val pending = synchronized(lock) {
            lru[key]?.let { return it }
            inFlight.getOrPut(key) {
                lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
                    DeckFontResolver(
                        declarations = key.declarations,
                        resourceLoader = loader,
                    )
                }
            }
        }
        try {
            val created = pending.value
            synchronized(lock) {
                return lru.getOrPut(key) { created }
            }
        } finally {
            synchronized(lock) { inFlight.remove(key, pending) }
        }
    }
}

@Composable
actual fun rememberDocumentFontResolverHandle(
    document: DeckDocument,
    fontsDir: String?,
    extraFontDirs: List<String>,
): Any? = remember(document.id, document.fonts, fontsDir, extraFontDirs, DocumentFontFilesRevision.current) {
    // The deck id picks the `<deckId>.assets/` folder, so two decks in one folder never share one.
    createDocumentFontResolver(document, fontsDir, extraFontDirs)
}

/**
 * The shared font resolver for [document]'s declared fonts, or `null` when it declares none.
 *
 * A declared `src` such as `fonts/bitter/Bitter[wght].ttf` resolves, in order, inside
 * `<fontsDir>/<deckId>.assets/`, inside [fontsDir] itself, the same two places under
 * `-Dciacola.decks.dir`, and then on the classpath. A `src` never resolves outside those roots.
 * [fontsDir] is the deck's own assets folder, or the folder that holds the `.deck.json` when the
 * deck has none, so Studio, the headless CLI, the linter and every export load the same files. The
 * assets folder of a renamed deck is not `<deckId>.assets/`: it is searched first, and then
 * `<deckId>.assets/` and the folder that holds both. A preview can add [extraFontDirs], such as the
 * app's Google Fonts cache. They are searched before those places, because a deck can have a broken file with
 * the same name.
 */
fun createDocumentFontResolver(
    document: DeckDocument,
    fontsDir: String? = null,
    extraFontDirs: List<String> = emptyList(),
): DeckFontResolver? = if (document.fonts.isEmpty()) {
    null
} else {
    SharedDeckFontResolverCache.getOrCreate(
        declarations = document.fonts,
        fallbackDirs = (extraFontDirs.filter { it.isNotBlank() }.map(::File) + documentFontDirectories(document.id, fontsDir))
            .distinctBy { it.absolutePath },
    )
}

/** The folders a deck's declared font files load from, in search order: see [createDocumentFontResolver]. */
fun documentFontDirectories(deckId: String, fontsDir: String?): List<File> = buildList {
    fun addRoot(dir: File) {
        if (deckId.isNotBlank()) add(File(dir, "$deckId.assets"))
        add(dir)
    }
    if (!fontsDir.isNullOrBlank()) {
        val root = File(fontsDir)
        addRoot(root)
        // An assets folder: the deck folder is its parent, as for images (see DocumentAssetLoader).
        if (root.name.endsWith(".assets")) root.parentFile?.let(::addRoot)
    }
    val decksProp = System.getProperty("ciacola.decks.dir")
    if (!decksProp.isNullOrBlank()) addRoot(File(decksProp))
}.distinctBy { it.absolutePath }

/**
 * The file on disk that a declared font [src] of [document] loads from, or `null` when it loads
 * from the classpath (a built-in font) or is missing.
 */
fun documentFontFile(document: DeckDocument, fontsDir: String?, src: String): File? =
    ClasspathFontResourceLoader(fallbackDirectories = documentFontDirectories(document.id, fontsDir)).locateFile(src)

actual fun Modifier.applyDocumentLayerState(state: LayerState, fadeUnbounded: Boolean, overflow: NodeVisualOverflow): Modifier =
    this.applyLayerState(state, fadeUnbounded, overflow)

actual fun Modifier.applyDocumentLayerState(
    fadeUnbounded: Boolean,
    overflow: NodeVisualOverflow,
    stateProvider: () -> LayerState,
): Modifier = this.applyLayerState(fadeUnbounded, overflow, stateProvider)

actual fun Modifier.applyDocumentContentEffect(
    effectId: String,
    kind: EffectBuildKind,
    progress: Float,
    args: EffectArgs,
    reducedMotion: Boolean,
): Modifier = this.applyContentEffect(
    effectId = effectId,
    kind = kind,
    progress = progress,
    args = args,
    reducedMotion = reducedMotion,
)

actual fun Modifier.applyDocumentContentEffect(
    effectProvider: () -> ContentEffectInvocation?,
    reducedMotion: Boolean,
    ink: ContentEffectInk?,
    overflow: NodeVisualOverflow,
    measuresInk: Boolean,
): Modifier = this.applyContentEffectDynamic(
    effectIdProvider = { effectProvider()?.effectId },
    kindProvider = { effectProvider()?.kind ?: EffectBuildKind.Enter },
    progressProvider = { effectProvider()?.progress ?: 1f },
    argsProvider = { effectProvider()?.args ?: EffectArgs.Empty },
    reducedMotion = reducedMotion,
    inkProvider = { ink?.fractions },
    overflow = overflow,
).let { if (ink != null && measuresInk) it.contentEffectInkProbe(ink, active = { effectProvider() != null }) else it }

@Composable
actual fun DocumentShapePayloadView(
    payload: ShapePayload,
    colorResolver: DocumentColorResolver,
    density: Density,
    deckId: String,
    assetsRootDir: String?,
    pathTrim: PathTrimState?,
    modifier: Modifier,
    shapeReferenceSize: Size?,
    payloadProvider: (() -> ShapePayload)?,
    pathTrimProvider: (() -> PathTrimState?)?,
    shapeReferenceSizeProvider: (() -> Size?)?,
) {
    // A painter, not a bitmap, so an SVG fill draws too.
    val imageCache = remember(deckId, assetsRootDir) {
        DocumentImageHolder(deckId, assetsRootDir, DocumentAssetLoader::loadPainter)
    }
    val initialSvgPath = remember(payload.geometry) {
        (payload.geometry as? ShapeGeometry.Path)?.let { geom ->
            runCatching { parseSvgPath(geom.path) }.getOrNull()
        }
    }
    val svgCache = remember(payload.geometry) {
        object {
            var geom: ShapeGeometry = payload.geometry
            var path: Path? = initialSvgPath
            fun resolve(geometry: ShapeGeometry): Path? {
                if (geometry == geom) return path
                geom = geometry
                path = (geometry as? ShapeGeometry.Path)?.let { g ->
                    runCatching { parseSvgPath(g.path) }.getOrNull()
                }
                return path
            }
        }
    }

    val scratchPath = remember { Path() }
    val scratchMatrix = remember { Matrix() }

    Canvas(modifier = modifier) {
        val activePayload = payloadProvider?.invoke() ?: payload
        val activePathTrim = pathTrimProvider?.invoke() ?: pathTrim
        val activeRefSize = shapeReferenceSizeProvider?.invoke() ?: shapeReferenceSize
        val customSvgPath = svgCache.resolve(activePayload.geometry)

        val shapePath = buildShapePath(
            geometry = activePayload.geometry,
            customSvgPath = customSvgPath,
            cornerRadiusPx = (activePayload.cornerRadius ?: 0.0).toFloat().coerceAtLeast(0f),
            strokeWidthPx = (activePayload.effectiveStroke?.width ?: 2.0).toFloat(),
            size = size,
            referenceSize = activeRefSize,
            outPath = scratchPath,
            scratchMatrix = scratchMatrix,
        )

        // A line draws only with its stroke: the default line stroke when it has none, and never a fill.
        val stroke = activePayload.effectiveStroke
        val isLine = activePayload.geometry == ShapeGeometry.Line
        val hasVisibleStroke = stroke != null && stroke.width > 0.0
        val fillAlpha = when {
            activePathTrim == null -> 1f
            hasVisibleStroke -> {
                val t = ((activePathTrim.visibleFraction - 0.75f) / 0.25f).coerceIn(0f, 1f)
                val smooth = t * t * (3f - 2f * t)
                (smooth * activePathTrim.alpha).coerceIn(0f, 1f)
            }
            activePathTrim.visibleFraction <= 1e-4f -> 0f
            else -> activePathTrim.alpha.coerceIn(0f, 1f)
        }

        // 1. Fill (with late smoothstep fade when bordered, or progressive clip-reveal when stroke-less)
        if (!isLine && activePayload.fill != null && fillAlpha > 0f) {
            val drawFillContent: DrawScope.() -> Unit = {
                when (val fill = activePayload.fill) {
                    is Fill.Solid -> {
                        val c = colorResolver.resolve(fill.color, Color.Transparent)
                        if (c.alpha > 0f) {
                            drawPath(path = shapePath, color = c, alpha = fillAlpha)
                        }
                    }
                    is Fill.Gradient -> {
                        val brush = fill.gradient.toComposeBrush(size, colorResolver)
                        drawDithered(brush, fillAlpha) { canvas, paint -> canvas.drawPath(shapePath, paint) }
                    }
                    is Fill.Image -> {
                        val painter = imageCache.resolve(fill.image.src)
                        if (painter != null) {
                            val tintColor = fill.image.tint?.let { colorResolver.resolveOrNull(it) }
                            // Without a `fit`, a shape stretches its image to the frame.
                            val srcSize = painter.intrinsicSize
                            val scale = parseDocumentContentScale(fill.image.fit ?: "fill").computeScaleFactor(srcSize, size)
                            val dstSize = Size(srcSize.width * scale.scaleX, srcSize.height * scale.scaleY)
                            clipPath(shapePath) {
                                translate(
                                    left = ((size.width - dstSize.width) / 2f).roundToInt().toFloat(),
                                    top = ((size.height - dstSize.height) / 2f).roundToInt().toFloat(),
                                ) {
                                    with(painter) {
                                        draw(dstSize, alpha = fillAlpha, colorFilter = tintColor?.let { ColorFilter.tint(it) })
                                    }
                                }
                            }
                        }
                    }
                    null -> Unit
                }
            }

            val needsClipReveal = activePathTrim != null && !hasVisibleStroke &&
                (activePathTrim.startFraction > 1e-4f || activePathTrim.endFraction < 1f - 1e-4f)
            if (needsClipReveal) {
                val startF = activePathTrim!!.startFraction.coerceIn(0f, 1f)
                val endF = activePathTrim.endFraction.coerceIn(startF, 1f)
                if (size.height > size.width * 1.5f) {
                    clipRect(
                        left = 0f,
                        top = startF * size.height,
                        right = size.width,
                        bottom = endF * size.height,
                    ) { drawFillContent() }
                } else {
                    clipRect(
                        left = startF * size.width,
                        top = 0f,
                        right = endF * size.width,
                        bottom = size.height,
                    ) { drawFillContent() }
                }
            } else {
                drawFillContent()
            }
        }

        // 2. Stroke (+ Path-tier lineDraw and LineHeads)
        if (hasVisibleStroke) {
            val strokeColor = colorResolver.resolve(stroke!!.color, Color.Transparent)
            if (strokeColor.alpha > 0f) {
                drawStrokedPathWithHeads(
                    source = shapePath,
                    strokeSpec = stroke,
                    strokeColor = strokeColor,
                    minStrokePx = 0.5f,
                    heads = activePayload.drawnHeads,
                    pathTrim = activePathTrim,
                )
            }
        }
    }
}

@Composable
actual fun DocumentImagePayloadView(
    deckId: String,
    src: String,
    fit: String,
    tint: Color?,
    assetsRootDir: String?,
    modifier: Modifier,
    playback: DocumentImagePlayback?,
    payloadProvider: (() -> ImagePayload)?,
    colorResolver: DocumentColorResolver?,
) {
    val shown = playback?.let { rememberShownPlayback(deckId, assetsRootDir, it, payloadProvider) }
    // While a clip changes, the image on this side of the midpoint gives the source, the fit and the tint.
    val side = shown?.payload?.takeIf { shown !== playback }
    val clipTint = if (side == null) tint else side.tint?.let { colorResolver?.resolveOrNull(it) ?: tint }
    if (shown != null && DocumentClipView(
            deckId = deckId,
            src = side?.src ?: src,
            assetsRootDir = assetsRootDir,
            contentScale = DocumentAssetLoader.parseContentScale(if (side == null) fit else side.fit),
            colorFilter = clipTint?.let { ColorFilter.tint(it) },
            playback = shown,
            modifier = modifier,
        )
    ) {
        return
    }
    val version = rememberDocumentImageVersion(deckId, src, assetsRootDir)
    if (payloadProvider != null) {
        val painterCache = remember(deckId, assetsRootDir) {
            DocumentImageHolder(deckId, assetsRootDir, DocumentAssetLoader::loadPainter)
        }
        // The image that a change shows now, when its file cannot be loaded.
        val missingSrc by remember(painterCache, payloadProvider) {
            derivedStateOf { payloadProvider().src.takeIf { painterCache.resolve(it) == null } }
        }
        val missing = missingSrc
        if (missing != null) {
            MissingImagePlaceholder(src = missing, modifier = modifier)
            return
        }
        val initialTint = tint
        val lensBitmap = if (LocalLoupeBitmapRegistry.current != null) {
            remember(deckId, src, assetsRootDir, version) { DocumentAssetLoader.loadImageBitmap(deckId, src, assetsRootDir) }
        } else {
            null
        }
        val baseMod = if (lensBitmap != null) {
            modifier.loupeBitmapSource(
                lensBitmap,
                DocumentAssetLoader.parseContentScale(fit),
                initialTint?.let { ColorFilter.tint(it) },
            )
        } else {
            modifier
        }
        val sizedMod = baseMod.layout { measurable, constraints ->
            if (constraints.hasFixedWidth && constraints.hasFixedHeight) {
                val p = measurable.measure(constraints)
                layout(p.width, p.height) { p.place(0, 0) }
            } else {
                val active = payloadProvider()
                val painter = painterCache.resolve(active.src)
                val srcSize = painter?.intrinsicSize ?: Size.Unspecified
                val target = if (srcSize.width.isFinite() && srcSize.height.isFinite() && srcSize.width > 0f && srcSize.height > 0f) {
                    val contentScale = DocumentAssetLoader.parseContentScale(active.fit)
                    // The size that `Image` takes at rest: fit the source into the box that the constraints allow.
                    val box = Size(
                        width = constraints.constrainWidth(srcSize.width.roundToInt()).toFloat(),
                        height = constraints.constrainHeight(srcSize.height.roundToInt()).toFloat(),
                    )
                    val scale = if (box.isEmpty()) ScaleFactor(0f, 0f) else contentScale.computeScaleFactor(srcSize, box)
                    IntSize(
                        constraints.constrainWidth((srcSize.width * scale.scaleX).roundToInt()),
                        constraints.constrainHeight((srcSize.height * scale.scaleY).roundToInt()),
                    )
                } else {
                    IntSize(constraints.minWidth, constraints.minHeight)
                }
                val p = measurable.measure(Constraints.fixed(target.width, target.height))
                layout(p.width, p.height) { p.place(0, 0) }
            }
        }
        Canvas(modifier = sizedMod) {
            val active = payloadProvider()
            val painter = painterCache.resolve(active.src) ?: return@Canvas
            // No fallback to `fit`: in a Magic Move that is the incoming slide's, and no fit means contain.
            val contentScale = DocumentAssetLoader.parseContentScale(active.fit)
            val resolvedTint = active.tint?.let { token ->
                colorResolver?.resolveOrNull(token)
            } ?: if (active.tint == null) null else initialTint
            val colorFilter = resolvedTint?.let { ColorFilter.tint(it) }
            val srcSize = painter.intrinsicSize
            val dstSize = if (srcSize.width.isFinite() && srcSize.height.isFinite() && srcSize.width > 0f && srcSize.height > 0f) {
                val sf = contentScale.computeScaleFactor(srcSize, size)
                Size(srcSize.width * sf.scaleX, srcSize.height * sf.scaleY)
            } else {
                size
            }
            val dx = (size.width - dstSize.width) * 0.5f
            val dy = (size.height - dstSize.height) * 0.5f
            clipRect {
                translate(dx, dy) {
                    with(painter) {
                        draw(dstSize, alpha = 1f, colorFilter = colorFilter)
                    }
                }
            }
        }
        return
    }
    val painter = remember(deckId, src, assetsRootDir, version) {
        DocumentAssetLoader.loadPainter(deckId, src, assetsRootDir)
    }
    if (painter != null) {
        val contentScale = DocumentAssetLoader.parseContentScale(fit)
        val colorFilter = tint?.let { ColorFilter.tint(it) }
        // Inside a nearest-sampling glass loupe the lens redraws this bitmap itself.
        val lensBitmap = if (LocalLoupeBitmapRegistry.current != null) {
            remember(deckId, src, assetsRootDir, version) { DocumentAssetLoader.loadImageBitmap(deckId, src, assetsRootDir) }
        } else {
            null
        }
        Image(
            painter = painter,
            contentDescription = src,
            contentScale = contentScale,
            colorFilter = colorFilter,
            modifier = modifier.loupeBitmapSource(lensBitmap, contentScale, colorFilter),
        )
    } else {
        MissingImagePlaceholder(src = src, modifier = modifier)
    }
}

@Composable
actual fun DocumentImageFillView(
    deckId: String,
    src: String,
    fit: String,
    tint: Color?,
    assetsRootDir: String?,
    modifier: Modifier,
) {
    val version = rememberDocumentImageVersion(deckId, src, assetsRootDir)
    val painter = remember(deckId, src, assetsRootDir, version) {
        DocumentAssetLoader.loadPainter(deckId, src, assetsRootDir)
    }
    if (painter != null) {
        Image(
            painter = painter,
            contentDescription = null,
            contentScale = DocumentAssetLoader.parseContentScale(fit),
            colorFilter = tint?.let { ColorFilter.tint(it) },
            modifier = modifier,
        )
    }
}

internal actual fun loadDocumentImagePainter(
    deckId: String,
    src: String,
    assetsRootDir: String?,
): Painter? = DocumentAssetLoader.loadPainter(deckId, src, assetsRootDir)

internal actual fun documentImageVersion(deckId: String, src: String, assetsRootDir: String?): IntState =
    DocumentAssetLoader.version(deckId, src, assetsRootDir)

/** The current [documentImageVersion]: a key for what a composition remembers of the image. */
@Composable
internal fun rememberDocumentImageVersion(deckId: String, src: String, assetsRootDir: String?): Int =
    remember(deckId, src, assetsRootDir) { documentImageVersion(deckId, src, assetsRootDir) }.intValue

@Composable
actual fun DocumentConnectorPayloadView(
    payload: ConnectorPayload,
    colorResolver: DocumentColorResolver,
    density: Density,
    pathTrim: PathTrimState?,
    modifier: Modifier,
    pathTrimProvider: (() -> PathTrimState?)?,
    payloadProvider: (() -> ConnectorPayload)?,
    elementId: String?,
    restDirections: (() -> ConnectorRestDirections?)?,
) {
    val anchorRegistry = LocalStageAnchorRegistry.current
    val overlayAnchorRegistry = LocalOverlayStageAnchorRegistry.current
    val inspectionRegistry = LocalStageInspectionRegistry.current
    if (anchorRegistry == null && overlayAnchorRegistry == null && inspectionRegistry == null) return
    val rootHolder = LocalStageRootCoordinates.current
    val dragPreview = LocalStageDragPreview.current
    val canvasCoordsHolder = remember { object { var coords: LayoutCoordinates? = null } }
    val sourcePath = remember { Path() }
    val routeBlend = remember { ConnectorRouteBlend() }
    val targets = remember(anchorRegistry, overlayAnchorRegistry, inspectionRegistry, rootHolder, dragPreview) {
        ConnectorTargets(anchorRegistry, overlayAnchorRegistry, inspectionRegistry, rootHolder, dragPreview)
    }
    // What the last frame drew: the visible part of the line and its arrowheads.
    val drawnShapes = remember { mutableListOf<StageDrawnShape>() }
    if (inspectionRegistry != null && elementId != null) {
        DisposableEffect(inspectionRegistry, elementId, rootHolder) {
            inspectionRegistry.recordDrawnLine(elementId, owner = drawnShapes) {
                val coords = canvasCoordsHolder.coords
                val stageRoot = rootHolder?.coordinates
                if (drawnShapes.isEmpty() || coords == null || stageRoot == null) null else StageDrawnLine(drawnShapes.toList(), coords, stageRoot)
            }
            onDispose { inspectionRegistry.removeDrawnLine(elementId, owner = drawnShapes) }
        }
    }
    val pickSlide = LocalStagePickSlide.current
    if (pickSlide != null && elementId != null) {
        DisposableEffect(pickSlide, elementId) {
            // Its own coordinates stand in for the stage, so the line answers in its own space.
            val ownLine: () -> StageDrawnLine? = { canvasCoordsHolder.coords?.let { StageDrawnLine(drawnShapes.toList(), it, it) } }
            pickSlide.lines[elementId] = ownLine
            onDispose { pickSlide.lines.remove(elementId, ownLine) }
        }
    }
    // The default colour goes through the resolver, so a slide palette replaces it.
    val defaultColor = remember(colorResolver) {
        colorResolver.resolveToken("accent") ?: colorResolver.baseTheme.colors.accent
    }

    Canvas(modifier = modifier.fillMaxSize().onPlaced { canvasCoordsHolder.coords = it }) {
        drawnShapes.clear()
        val activePayload = payloadProvider?.invoke() ?: payload
        val style = connectorStyleOf(activePayload.style) ?: ConnectorStyle.Arrow
        val strokeSpec = activePayload.effectiveStroke
        val strokeColor = colorResolver.resolve(activePayload.stroke?.color, defaultColor)
        val effectiveHeads = connectorHeadsOf(activePayload)
        val headLengthPx = deckHeadLengthPx(deckStrokePx(strokeSpec, MIN_CONNECTOR_STROKE_PX))
        val bendMarginPx = connectorBendMarginPx(headLengthPx)

        val canvasCoords = canvasCoordsHolder.coords
        val blend = activePayload.endsBlend
        val oldEnds = if (blend == null) null else targets.endpointsOf(blend.from, canvasCoords, layoutDirection)
        val newEnds = if (blend == null) null else targets.endpointsOf(blend.to, canvasCoords, layoutDirection)
        val rest = if (blend == null && activePayload.hasAutoSide) restDirections?.invoke() else null
        val moving = if (rest == null) null else targets.movingEndsOf(activePayload, rest, canvasCoords, layoutDirection)
        if (blend != null && oldEnds != null && newEnds != null) {
            routeBlend.build(oldEnds, newEnds, blend.share, style, bendMarginPx, sourcePath)
        } else if (moving != null) {
            when {
                moving.share == 0f || moving.before == moving.after -> buildConnectorPath(moving.before, style, sourcePath, bendMarginPx = bendMarginPx)
                moving.share == 1f -> buildConnectorPath(moving.after, style, sourcePath, bendMarginPx = bendMarginPx)
                else -> routeBlend.build(moving.before, moving.after, moving.share, style, bendMarginPx, sourcePath)
            }
        } else {
            // At rest, or with an element that is not on stage: the ends this payload names itself.
            val endpoints = targets.endpointsOf(activePayload, canvasCoords, layoutDirection) ?: return@Canvas
            buildConnectorPath(endpoints, style, sourcePath, bendMarginPx = bendMarginPx)
        }
        drawStrokedPathWithHeads(
            source = sourcePath,
            strokeSpec = strokeSpec,
            strokeColor = strokeColor,
            minStrokePx = MIN_CONNECTOR_STROKE_PX,
            heads = effectiveHeads,
            pathTrim = pathTrimProvider?.invoke() ?: pathTrim,
            onShape = { path, widthPx -> drawnShapes += StageDrawnShape(path, widthPx) },
        )
    }
}

private val ConnectorPayload.hasAutoSide: Boolean
    get() = listOf(fromAnchor, toAnchor).any { (connectorAnchorOf(it) ?: ConnectorAnchor.Auto) == ConnectorAnchor.Auto }

/** The thinnest line that a deck connector draws. */
private const val MIN_CONNECTOR_STROKE_PX = 1f

private fun deckStrokePx(stroke: StrokeSpec, minStrokePx: Float): Float = stroke.width.toFloat().coerceAtLeast(minStrokePx)

private fun DrawScope.drawStrokedPathWithHeads(
    source: Path,
    strokeSpec: StrokeSpec,
    strokeColor: Color,
    minStrokePx: Float,
    heads: LineHeads?,
    pathTrim: PathTrimState?,
    onShape: ((path: Path, strokeWidthPx: Float?) -> Unit)? = null,
) {
    val strokePx = deckStrokePx(strokeSpec, minStrokePx)
    val cap = parseStrokeCap(strokeSpec.cap)
    val join = parseStrokeJoin(strokeSpec.join)
    val headLenPx = deckHeadLengthPx(strokePx)
    val hasActiveHeads = heads != null && (heads.start != HeadStyle.None || heads.end != HeadStyle.None)
    if (pathTrim == null && !hasActiveHeads) {
        onShape?.invoke(source, strokePx)
        drawPath(
            path = source,
            color = strokeColor,
            style = Stroke(
                width = strokePx,
                cap = cap,
                join = join,
                pathEffect = buildDashPathEffect(strokeSpec.dash, cap),
            ),
        )
    } else {
        drawLineDrawPath(
            source = source,
            state = pathTrim ?: PathTrimState.Full,
            color = strokeColor,
            strokeWidthPx = strokePx,
            cap = cap,
            join = join,
            heads = heads,
            headLengthPx = headLenPx,
            headAngleDegrees = 26.565f,
            dash = strokeSpec.dash,
            onShape = onShape,
        )
    }
}

private fun buildShapePath(
    geometry: ShapeGeometry,
    customSvgPath: Path?,
    cornerRadiusPx: Float,
    strokeWidthPx: Float,
    size: Size,
    referenceSize: Size? = null,
    outPath: Path,
    scratchMatrix: Matrix,
): Path {
    val w = size.width.coerceAtLeast(1f)
    val h = size.height.coerceAtLeast(1f)
    return when (geometry) {
        ShapeGeometry.Rect -> outPath.apply {
            reset()
            if (cornerRadiusPx > 0f) {
                val clampedR = cornerRadiusPx.coerceAtMost(minOf(w, h) * 0.5f)
                addRoundRect(RoundRect(Rect(0f, 0f, w, h), CornerRadius(clampedR, clampedR)))
            } else {
                addRect(Rect(0f, 0f, w, h))
            }
        }
        ShapeGeometry.Ellipse -> outPath.apply {
            reset()
            addOval(Rect(0f, 0f, w, h))
        }
        ShapeGeometry.Line -> outPath.apply {
            reset()
            val threshold = maxOf(4f, strokeWidthPx * 2f)
            when {
                h <= threshold -> {
                    moveTo(0f, h / 2f)
                    lineTo(w, h / 2f)
                }
                w <= threshold -> {
                    moveTo(w / 2f, 0f)
                    lineTo(w / 2f, h)
                }
                else -> {
                    moveTo(0f, 0f)
                    lineTo(w, h)
                }
            }
        }
        is ShapeGeometry.Path -> {
            val src = customSvgPath ?: return outPath.apply { reset() }
            if (referenceSize != null &&
                referenceSize.width > 0.5f &&
                referenceSize.height > 0.5f &&
                (abs(w - referenceSize.width) > 0.5f || abs(h - referenceSize.height) > 0.5f)
            ) {
                val sx = w / referenceSize.width
                val sy = h / referenceSize.height
                scratchMatrix.reset()
                scratchMatrix.scale(sx, sy)
                outPath.apply {
                    reset()
                    addPath(src)
                    transform(scratchMatrix)
                }
            } else {
                src
            }
        }
    }
}

actual fun documentFontAxisDefaults(
    fontResolverHandle: Any?,
    familyName: String?,
    italic: Boolean,
): Map<String, Double> {
    val fontResolver = fontResolverHandle as? DeckFontResolver ?: return emptyMap()
    if (familyName.isNullOrBlank()) return emptyMap()
    return fontResolver.variationAxes(familyName, italic).associate { it.tag to it.defaultValue.toDouble() }
}

actual fun resolveDocumentFontStyle(
    fontResolverHandle: Any?,
    familyName: String?,
    style: TextStyle,
    axes: Map<String, Double>,
): TextStyle {
    val fontResolver = fontResolverHandle as? DeckFontResolver ?: return style
    return if (!familyName.isNullOrBlank()) {
        fontResolver.resolveTextStyle(
            familyName = familyName,
            style = style,
            disableOptionalLigatures = false,
            axes = axes,
        )
    } else {
        fontResolver.applyAxes(fontResolver.clampStyleWeights(style), axes)
    }
}
