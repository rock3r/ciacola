package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import dev.bnorm.storyboard.easel.export.OffscreenSceneThread
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.SceneMode
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.render.DocumentImageReloads
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.buildDocumentStoryboard
import dev.sebastiano.ciacola.document.zoomedSlides
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.nio.IntBuffer
import java.nio.file.Path
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.impl.BufferUtil

private const val TRANSPARENT_HEX_COLOR: String = "#00000000"

private val AUDIT_SCENE = LintBackdropSceneHost.SceneSpec(LINT_AUDIT_WIDTH, LINT_AUDIT_HEIGHT, density = 0.5f)

internal data class RealSlideRenderResult(
    val buffer: StagePixelBuffer,
    val glyphBoundsByNodeId: Map<String, Rect>,
    /** The areas of the letters of each run, by node id. A text whose areas are not known is left out. */
    val runAreasByNodeId: Map<String, List<List<RunLineArea>>> = emptyMap(),
)

/** What a render says about where its texts are. */
private class RenderedTextPlaces(
    val glyphBounds: Map<String, Rect>,
    /** For a table: the areas of the text of each cell, row by row. A cell with an empty text is left out. */
    val runAreas: Map<String, List<List<RunLineArea>>>,
)

/**
 * Reused `480x270` (`Density(0.5f)`) real-slide renderer for pixel-fallback contrast audits. It renders in
 * the offscreen scene that all engines share (see [LintBackdropSceneHost]).
 *
 * Renders the real slide through [buildDocumentStoryboard] in an isolated [RenderSession.forStill]
 * with text glyphs masked to `#00000000`, capturing BOTH genuine rendered backdrop pixels (over real
 * images, gradients, shapes, and live SkSL/Jewel specimens) AND laid-out glyph bounds from Compose
 * `SemanticsActions.GetTextLayoutResult`.
 *
 * When [renderCacheMaxBytes] is above zero, a [LintBackdropRenderCache] keeps each render's pixels and
 * glyph bounds, keyed by a digest of all inputs of the render (see [renderInputDigest]), so a state that
 * was rendered before is not rendered again. [assetFingerprints] gives the content fingerprints of the assets that the first slide of a document draws;
 * they are part of the key, so a changed asset file is rendered again.
 */
/** The 256-bit digest of a render's inputs: the only key the render cache keeps. */
internal data class RenderInputDigest(val w0: Long, val w1: Long, val w2: Long, val w3: Long)

private val digestJson = Json { encodeDefaults = true }

/** The folder that checks load a deck's images from. */
internal fun lintAssetsRootDir(deckDir: Path?, assetsDir: Path?): String? = (assetsDir ?: deckDir)?.toAbsolutePath()?.toString()

/**
 * These fingerprints of asset files, with a mark on each image that still draws as it was before its
 * file changed. A picture drawn then is not kept as a picture of the new file. The mark goes away with
 * the reload, and does not count reloads: pictures kept on disk must stay good after a restart.
 */
internal fun Map<String, String>.withOldImages(deckId: String, assetsRootDir: String?): Map<String, String> =
    mapValues { (src, fingerprint) ->
        DocumentImageReloads.oldImage(deckId, src, assetsRootDir)?.let { "$fingerprint:draws:$it" } ?: fingerprint
    }

/** The folder that checks load a deck's fonts from, or `null` for a deck that is not a file on disk. */
internal fun lintFontsDir(deckDir: Path?, assetsDir: Path?): Path? = deckDir?.let { assetsDir ?: it }

internal class DocumentDeckLintBackdropRenderer(
    private val specimens: DeckSpecimenRegistry,
    renderCacheMaxBytes: Long = 0L,
    private val assetFingerprints: (DeckDocument, Path?, Path?) -> Map<String, String> = { _, _, _ -> emptyMap() },
) : AutoCloseable {

    private data class RealSlideRenderRequest(
        val backdropDocument: DeckDocument,
        val beat: Int,
        val config: DocumentRenderConfig,
    )

    // The scene is shared by all engines (see [LintBackdropSceneHost]); the bitmaps belong to this renderer.
    private var pixelBitmap: Bitmap? = null
    private var pixelBuffer: SkiaBitmapPixelBuffer? = null
    private val renderCache = if (renderCacheMaxBytes > 0L) LintBackdropRenderCache(renderCacheMaxBytes) else null

    // Audits sample a kept render from this bitmap. Like the render bitmap, it is read on the check's thread.
    private var sampleBitmap: Bitmap? = null
    private var sampleBuffer: SkiaBitmapPixelBuffer? = null

    fun cacheStats(): LintRenderCacheStats = renderCache?.stats() ?: LintRenderCacheStats(0, 0, 0, 0L)

    fun clearCache() {
        renderCache?.clear()
    }

    fun estimatedBytes(): Long {
        var bytes = cacheStats().bytes
        if (pixelBitmap != null) bytes += LINT_AUDIT_WIDTH.toLong() * LINT_AUDIT_HEIGHT.toLong() * 4L
        if (sampleBitmap != null) bytes += LINT_AUDIT_WIDTH.toLong() * LINT_AUDIT_HEIGHT.toLong() * 4L
        // The shared scene's surface. Every engine counts it, so a sum over engines counts it more than once.
        return bytes + LintBackdropSceneHost.estimatedBytes()
    }

    fun renderRealSlideBackdropBuffer(
        document: DeckDocument,
        slide: SlideSpec,
        beat: Int,
        themeName: String,
        deckDir: Path?,
        assetsDir: Path?,
        excludedOverlayNodeIds: Set<String> = emptySet(),
        runTextsByNodeId: Map<String, List<String>> = emptyMap(),
    ): RealSlideRenderResult? {
        val request = buildRequest(document, slide, beat, themeName, deckDir, assetsDir, excludedOverlayNodeIds)
        val stageWidth = document.stage.width.toFloat().coerceAtLeast(1f)
        val stageHeight = document.stage.height.toFloat().coerceAtLeast(1f)
        val cache = renderCache
        val key = cache?.let { renderInputDigest(request, assetFingerprints(request.backdropDocument, deckDir, assetsDir)) }
        if (cache != null && key != null) {
            cache.get(key)?.let { kept ->
                val buffer = loadSampleBuffer(kept) ?: return null
                return RealSlideRenderResult(buffer, kept.glyphBoundsByNodeId, kept.runAreasByNodeId)
            }
        }
        // The scene must be laid out on the AWT event thread: Compose posts its RectList callbacks
        // there, and they corrupt a scene that another thread is laying out at the same time.
        val places = OffscreenSceneThread.invokeAndWait {
            renderOnSceneThread(request, stageWidth, stageHeight, runTextsByNodeId)
        } ?: return null
        // Audits sample the render bitmap itself, here on the check's thread, until the next render.
        val buffer = checkNotNull(pixelBuffer)
        if (cache != null && key != null) {
            pixelBitmap?.let { bitmap ->
                withPixels(bitmap) { pixels ->
                    cache.put(key, pixels, LINT_AUDIT_WIDTH, LINT_AUDIT_HEIGHT, places.glyphBounds, places.runAreas)
                }
            }
        }
        return RealSlideRenderResult(buffer, places.glyphBounds, places.runAreas)
    }

    /**
     * A SHA-256 digest of every input of a render, so the cache keeps no document. It covers the masked
     * document of one slide and the slides in its zoom thumbnails (serialized with defaults, plus the fields that serialization skips,
     * [SlideSpec.settledFromBeat] and [SlideSpec.simulation]), the beat, the render configuration and the asset fingerprints. Each
     * part is length-prefixed, so two different inputs cannot produce the same byte stream. The specimen
     * registry is not hashed: it is fixed for this renderer, and so for its cache.
     */
    private fun renderInputDigest(request: RealSlideRenderRequest, assetFingerprints: Map<String, String>): RenderInputDigest {
        val digest = MessageDigest.getInstance("SHA-256")
        fun part(text: String?) {
            val bytes = (text ?: "").toByteArray(Charsets.UTF_8)
            digest.update(ByteBuffer.allocate(5).put(if (text == null) 0 else 1).putInt(bytes.size).array())
            digest.update(bytes)
        }
        part(digestJson.encodeToString(DeckDocument.serializer(), request.backdropDocument))
        part(request.backdropDocument.slides.map { it.settledFromBeat }.toString())
        for (slide in request.backdropDocument.slides) {
            part(slide.simulation?.let { digestJson.encodeToString(ListSerializer(NodeSpec.serializer()), it.nodes) })
        }
        part(request.beat.toString())
        part(request.config.copy(specimens = DeckSpecimenRegistry.Empty).toString())
        for ((asset, fingerprint) in assetFingerprints.toSortedMap()) {
            part(asset)
            part(fingerprint)
        }
        val words = ByteBuffer.wrap(digest.digest())
        return RenderInputDigest(words.long, words.long, words.long, words.long)
    }

    private fun buildRequest(
        document: DeckDocument,
        slide: SlideSpec,
        beat: Int,
        themeName: String,
        deckDir: Path?,
        assetsDir: Path?,
        excludedOverlayNodeIds: Set<String>,
    ): RealSlideRenderRequest {
        val backdropSlide = hideTextGlyphsInSlide(slide, excludedOverlayNodeIds).copy(skipped = false)
        // A zoom thumbnail draws another slide, so that slide must be in the document too. It is marked as skipped,
        // so it is not a scene. Its content is already filled in from its hub, so it no longer needs one.
        val zoomed = document.zoomedSlides(slide).filter { it.id != slide.id }.map { it.copy(skipped = true, reprise = null) }
        val backdropDoc = document.copy(slides = listOf(backdropSlide) + zoomed)
        val assetsRootDir = lintAssetsRootDir(deckDir, assetsDir)
        val fontsDir = lintFontsDir(deckDir, assetsDir)?.toAbsolutePath()?.toString()
        val renderConfig = DocumentRenderConfig(
            themeName = themeName,
            specimens = specimens,
            reducedMotion = true,
            assetsRootDir = assetsRootDir,
            fontsDir = fontsDir,
            baseDensity = 2f,
            isEditMode = false,
        )
        return RealSlideRenderRequest(
            backdropDocument = backdropDoc,
            beat = beat.coerceIn(0, (backdropSlide.beats.size - 1).coerceAtLeast(0)),
            config = renderConfig,
        )
    }

    private fun loadSampleBuffer(kept: LintBackdropRenderCache.Entry): SkiaBitmapPixelBuffer? {
        val bitmap = sampleBitmap ?: Bitmap().apply {
            allocPixels(ImageInfo(LINT_AUDIT_WIDTH, LINT_AUDIT_HEIGHT, ColorType.BGRA_8888, ColorAlphaType.PREMUL))
        }.also { sampleBitmap = it }
        withPixels(bitmap) { pixels -> kept.decodeInto(pixels) } ?: return null
        return sampleBuffer ?: SkiaBitmapPixelBuffer(bitmap).also { sampleBuffer = it }
    }

    /**
     * Runs [block] on the pixels of [bitmap], without a copy: one value per pixel, in the bitmap's own byte
     * order. Returns null when the bitmap has no pixels or its rows are padded.
     */
    private fun <T> withPixels(bitmap: Bitmap, block: (IntBuffer) -> T): T? {
        if (bitmap.rowBytes != LINT_AUDIT_WIDTH * 4) return null
        val pixmap = bitmap.peekPixels() ?: return null
        return try {
            val bytes = BufferUtil.getByteBufferFromPointer(pixmap.addr, LINT_AUDIT_WIDTH * LINT_AUDIT_HEIGHT * 4)
            block(bytes.order(ByteOrder.nativeOrder()).asIntBuffer())
        } finally {
            pixmap.close()
        }
    }

    private fun renderOnSceneThread(
        request: RealSlideRenderRequest,
        stageWidth: Float,
        stageHeight: Float,
        runTextsByNodeId: Map<String, List<String>>,
    ): RenderedTextPlaces? {
        val tableIds = DocumentThemeResolver.flattenNodes(request.backdropDocument.slides.first().nodes)
            .filter { it.table != null }.mapTo(HashSet()) { it.id }
        return runCatching {
            val bitmap = pixelBitmap ?: Bitmap().apply {
                allocPixels(ImageInfo(LINT_AUDIT_WIDTH, LINT_AUDIT_HEIGHT, ColorType.BGRA_8888, ColorAlphaType.PREMUL))
            }.also { pixelBitmap = it }
            if (pixelBuffer == null) pixelBuffer = SkiaBitmapPixelBuffer(bitmap)

            LintBackdropSceneHost.withScene(AUDIT_SCENE, content = { RealSlideBackdrop(request) }) { scene ->
                val image = scene.render(0L)
                val ok = try {
                    image.readPixels(bitmap)
                } finally {
                    image.close()
                }
                if (ok) extractTextPlacesFromSemantics(scene, stageWidth, stageHeight, runTextsByNodeId, tableIds) else null
            }
        }.getOrNull()
    }

    @Composable
    private fun RealSlideBackdrop(request: RealSlideRenderRequest) {
        val storyboard = remember(request) {
            buildDocumentStoryboard(
                session = RenderSession.forStill(request.backdropDocument),
                config = request.config,
            )
        }
        val animatic = rememberAnimatic(
            initialIndex = Storyboard.Index(0, request.beat),
            storyboard = { storyboard },
        )
        // In the centre: the samples and the places of the texts count from a centred slide.
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Easel(animatic, mode = SceneMode.Preview)
        }
    }

    /**
     * Samples genuine backdrop pixels strictly inside [sampleRect] from the `480x270` framebuffer
     * and returns the 10th percentile (worst-case robust) of [ratioOver], the contrast ratio over a pixel.
     */
    fun sampleWorstBackdropContrastRatio(
        buffer: StagePixelBuffer,
        sampleRect: Rect,
        stageWidth: Float,
        stageHeight: Float,
        ratioOver: (Color) -> Float,
    ): Float? {
        val bw = buffer.width
        val bh = buffer.height
        if (bw <= 0 || bh <= 0) return null

        val fitScale = min(bw / stageWidth.coerceAtLeast(1f), bh / stageHeight.coerceAtLeast(1f))
        val offsetX = (bw - stageWidth * fitScale) * 0.5f
        val offsetY = (bh - stageHeight * fitScale) * 0.5f

        val rawLeft = (offsetX + sampleRect.left * fitScale).roundToInt()
        val rawTop = (offsetY + sampleRect.top * fitScale).roundToInt()
        val rawRight = (offsetX + sampleRect.right * fitScale).roundToInt()
        val rawBottom = (offsetY + sampleRect.bottom * fitScale).roundToInt()
        if (rawRight < 0 || rawBottom < 0 || rawLeft >= bw || rawTop >= bh) return null

        val insetX = if (rawRight - rawLeft >= 4) 1 else 0
        val insetY = if (rawBottom - rawTop >= 4) 1 else 0
        val minX = (rawLeft + insetX).coerceIn(0, bw - 1)
        val maxX = (rawRight - insetX).coerceIn(minX, bw - 1)
        val minY = (rawTop + insetY).coerceIn(0, bh - 1)
        val maxY = (rawBottom - insetY).coerceIn(minY, bh - 1)

        val cols = 9
        val rows = 5
        val ratios = FloatArray(cols * rows)
        var idx = 0
        for (iy in 0 until rows) {
            val y = if (rows == 1) minY else minY + (maxY - minY) * iy / (rows - 1)
            for (ix in 0 until cols) {
                val x = if (cols == 1) minX else minX + (maxX - minX) * ix / (cols - 1)
                ratios[idx++] = ratioOver(buffer.opaqueColor(x, y))
            }
        }
        ratios.sort()
        return ratios[(ratios.size / 10).coerceIn(0, ratios.lastIndex)]
    }

    override fun close() {
        OffscreenSceneThread.invokeAndWait {
            runCatching { pixelBitmap?.close() }
            pixelBitmap = null
            pixelBuffer = null
        }
        runCatching { sampleBitmap?.close() }
        sampleBitmap = null
        sampleBuffer = null
        renderCache?.clear()
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun extractTextPlacesFromSemantics(
        scene: ImageComposeScene,
        stageWidth: Float,
        stageHeight: Float,
        runTextsByNodeId: Map<String, List<String>>,
        tableIds: Set<String>,
    ): RenderedTextPlaces {
        val fitScale = min(LINT_AUDIT_WIDTH / stageWidth, LINT_AUDIT_HEIGHT / stageHeight)
            .coerceAtLeast(0.0001f)
        val offsetX = (LINT_AUDIT_WIDTH - stageWidth * fitScale) * 0.5f
        val offsetY = (LINT_AUDIT_HEIGHT - stageHeight * fitScale) * 0.5f

        fun toStageRect(rootPx: Rect): Rect = Rect(
            left = ((rootPx.left - offsetX) / fitScale).coerceIn(0f, stageWidth),
            top = ((rootPx.top - offsetY) / fitScale).coerceIn(0f, stageHeight),
            right = ((rootPx.right - offsetX) / fitScale).coerceIn(0f, stageWidth),
            bottom = ((rootPx.bottom - offsetY) / fitScale).coerceIn(0f, stageHeight),
        )

        val result = HashMap<String, Rect>()
        val runAreas = HashMap<String, List<List<RunLineArea>>>()
        val layouts = ArrayList<TextLayoutResult>(2)

        fun walk(node: SemanticsNode, currentDocNodeId: String?) {
            val tag = node.config.getOrNull(SemanticsProperties.TestTag)
            val activeNodeId = if (tag != null && tag.startsWith("doc-node-")) {
                tag.removePrefix("doc-node-")
            } else {
                currentDocNodeId
            }

            if (activeNodeId != null) {
                val isCell = activeNodeId in tableIds
                val action = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)
                if (action != null) {
                    layouts.clear()
                    action.action?.invoke(layouts)
                    val nodeBox = node.boundsInRoot
                    val layout = layouts.firstOrNull()
                    val runTexts = if (isCell) layout?.let { listOf(it.layoutInput.text.text) } else runTextsByNodeId[activeNodeId]
                    if (layout != null && runTexts != null && layouts.size == 1) {
                        val areas = runCatching {
                            val coordinates = node.layoutInfo.coordinates
                            layout.runLineAreas(runTexts) { point ->
                                val root = coordinates.localToRoot(point)
                                Offset((root.x - offsetX) / fitScale, (root.y - offsetY) / fitScale)
                            }
                        }.getOrNull()
                        if (areas != null) {
                            val known = runAreas[activeNodeId]
                            runAreas[activeNodeId] = when {
                                known == null -> areas
                                isCell -> known + areas
                                else -> known.zip(areas) { a, b -> a + b }
                            }
                        }
                    }
                    if (layout != null && layout.lineCount > 0 && nodeBox.width > 0.5f && nodeBox.height > 0.5f) {
                        var minL = Float.POSITIVE_INFINITY
                        var minT = Float.POSITIVE_INFINITY
                        var maxR = Float.NEGATIVE_INFINITY
                        var maxB = Float.NEGATIVE_INFINITY
                        for (line in 0 until layout.lineCount) {
                            minL = min(minL, layout.getLineLeft(line))
                            minT = min(minT, layout.getLineTop(line))
                            maxR = kotlin.math.max(maxR, layout.getLineRight(line))
                            maxB = kotlin.math.max(maxB, layout.getLineBottom(line))
                        }
                        if (maxR > minL && maxB > minT) {
                            // Map the corners one by one: the text can fill only a part of a turned box.
                            val corners = runCatching {
                                val coordinates = node.layoutInfo.coordinates
                                listOf(Offset(minL, minT), Offset(maxR, minT), Offset(minL, maxB), Offset(maxR, maxB))
                                    .map { coordinates.localToRoot(it) }
                            }.getOrNull()
                            val glyphRootRect = if (corners == null) nodeBox else Rect(
                                left = corners.minOf { it.x },
                                top = corners.minOf { it.y },
                                right = corners.maxOf { it.x },
                                bottom = corners.maxOf { it.y },
                            )
                            val stageRect = toStageRect(glyphRootRect)
                            if (stageRect.width > 1f && stageRect.height > 1f) {
                                val prev = result[activeNodeId]
                                result[activeNodeId] = if (prev == null) stageRect else Rect(
                                    left = min(prev.left, stageRect.left),
                                    top = min(prev.top, stageRect.top),
                                    right = kotlin.math.max(prev.right, stageRect.right),
                                    bottom = kotlin.math.max(prev.bottom, stageRect.bottom),
                                )
                            }
                        }
                    }
                }
            }

            for (child in node.children) {
                walk(child, activeNodeId)
            }
        }

        for (owner in scene.semanticsOwners) {
            walk(owner.unmergedRootSemanticsNode, null)
        }
        return RenderedTextPlaces(result, runAreas)
    }

    private fun hideTextGlyphsInSlide(
        slide: SlideSpec,
        excludedOverlayNodeIds: Set<String>,
    ): SlideSpec =
        slide.copy(
            nodes = slide.nodes.map { hideTextGlyphsInNode(it, excludedOverlayNodeIds) },
            // The letters of a return slide's particle systems come from here.
            simulation = slide.simulation?.let { source ->
                source.copy(nodes = source.nodes.map { hideTextGlyphsInNode(it, excludedOverlayNodeIds) })
            },
        )

    private fun hideTextGlyphsInNode(
        node: NodeSpec,
        excludedOverlayNodeIds: Set<String>,
    ): NodeSpec {
        val hideWholeNode = node.id in excludedOverlayNodeIds
        val maskedText = node.text?.let { tp ->
            val maskedVal = when (val v = tp.value) {
                is RichTextValue.Plain -> v
                is RichTextValue.Runs -> RichTextValue.Runs(
                    v.runs.map { run -> run.copy(color = TRANSPARENT_HEX_COLOR) },
                )
            }
            tp.copy(value = maskedVal, color = TRANSPARENT_HEX_COLOR)
        }
        val maskedBuilds = if (node.builds.isEmpty()) {
            node.builds
        } else {
            node.builds.map { build ->
                if (build is Build.Change) {
                    val patched = LinkedHashMap(build.set)
                    var modified = false
                    if (hideWholeNode && "opacity" in patched) {
                        patched["opacity"] = JsonPrimitive(0.0)
                        modified = true
                    }
                    val textObj = build.set["text"] as? JsonObject
                    if (textObj != null) {
                        val patchedTextObj = JsonObject(
                            LinkedHashMap(textObj).apply {
                                put("color", JsonPrimitive(TRANSPARENT_HEX_COLOR))
                                val valEl = get("value")
                                if (valEl is JsonArray) {
                                    put(
                                        "value",
                                        JsonArray(
                                            valEl.map { elem ->
                                                if (elem is JsonObject) {
                                                    JsonObject(
                                                        LinkedHashMap(elem).apply {
                                                            put("color", JsonPrimitive(TRANSPARENT_HEX_COLOR))
                                                        },
                                                    )
                                                } else {
                                                    elem
                                                }
                                            },
                                        ),
                                    )
                                }
                            },
                        )
                        patched["text"] = patchedTextObj
                        modified = true
                    }
                    if (modified) build.copy(set = JsonObject(patched)) else build
                } else {
                    build
                }
            }
        }
        return node.copy(
            opacity = if (hideWholeNode) 0.0 else node.opacity,
            text = maskedText,
            builds = maskedBuilds,
            stack = node.stack?.let { c -> c.copy(children = c.children.map { hideTextGlyphsInNode(it, excludedOverlayNodeIds) }) },
            row = node.row?.let { c -> c.copy(children = c.children.map { hideTextGlyphsInNode(it, excludedOverlayNodeIds) }) },
            column = node.column?.let { c -> c.copy(children = c.children.map { hideTextGlyphsInNode(it, excludedOverlayNodeIds) }) },
            loupe = node.loupe?.let { l -> l.copy(children = l.children.map { hideTextGlyphsInNode(it, excludedOverlayNodeIds) }) },
        )
    }
}
