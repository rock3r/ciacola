package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.IntState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaColorFilter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import dev.bnorm.storyboard.easel.export.OffscreenSceneThread
import dev.sebastiano.ciacola.animation.AnimationBudget
import dev.sebastiano.ciacola.animation.AnimationFrame
import dev.sebastiano.ciacola.animation.AnimationInfo
import dev.sebastiano.ciacola.animation.AnimationTooLargeException
import dev.sebastiano.ciacola.animation.decodeAnimatedFrames
import dev.sebastiano.ciacola.animation.decodeStillImage
import dev.sebastiano.ciacola.animation.probeAnimation as probeAnimationBytes
import dev.sebastiano.ciacola.animation.reachesItsEnd
import java.io.File
import java.util.Collections
import java.util.Optional
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image
import org.jetbrains.skia.Paint as SkiaPaint
import org.jetbrains.skia.Rect as SkiaRect
import org.jetbrains.skia.svg.SVGDOM
import org.jetbrains.skia.svg.SVGLength
import org.jetbrains.skia.svg.SVGLengthContext
import org.jetbrains.skia.svg.SVGLengthUnit

/**
 * True when [src] in `<deckId>.assets/` is a multi-frame GIF/WebP that the renderer plays as a clip.
 * Single-frame, missing or unreadable assets are stills, and so are clips over their decode budget
 * ([maxPixels], or the default), which render only their first frame. Cached, like the renderer's
 * own probe.
 */
fun isPlayableDocumentClip(deckId: String, src: String, assetsRootDir: String?, maxPixels: Long? = null): Boolean {
    val info = DocumentAssetLoader.probeAnimation(deckId, src, assetsRootDir) ?: return false
    return DocumentAssetLoader.fitsDecodeBudget(info, maxPixels)
}

/**
 * Decodes and caches [src]'s frames synchronously, so a later clip mount finds them ready instead of
 * showing a still while it decodes in the background. Slow: call it off the UI thread.
 */
fun preloadDocumentClip(deckId: String, src: String, assetsRootDir: String?, maxPixels: Long?) {
    DocumentAssetLoader.loadAnimation(deckId, src, assetsRootDir, maxPixels)
}

/** The width of an image file divided by its height, as a slide draws it, or `null` when it cannot be read. */
fun documentImageAspect(src: String, bytes: ByteArray): Double? = DocumentAssetLoader.imageAspect(src, bytes)

/**
 * Loads and caches raster (PNG/JPG/WebP) and vector (`.svg`) image assets for `<deckId>.assets/`
 * from an explicit [assetsRootDir], `-Dciacola.decks.dir`, or JVM classpath resources, plus the
 * decoded frames of animated GIF/WebP assets.
 */
internal object DocumentAssetLoader {
    /** See [documentImageAspect]. */
    fun imageAspect(src: String, bytes: ByteArray): Double? {
        val (width, height) = if (src.endsWith(".svg", ignoreCase = true)) {
            val size = createSvgPainter(bytes)?.intrinsicSize ?: return null
            size.width to size.height
        } else {
            runCatching { Image.makeFromEncoded(bytes).use { it.width.toFloat() to it.height.toFloat() } }.getOrNull() ?: return null
        }
        return if (width > 0f && height > 0f) width.toDouble() / height else null
    }

    private const val MAX_CACHE_ENTRIES = 128

    private val painterCache: MutableMap<String, Painter> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Painter>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Painter>?): Boolean =
                size > MAX_CACHE_ENTRIES
        },
    )

    private val bitmapCache: MutableMap<String, ImageBitmap> = Collections.synchronizedMap(
        object : LinkedHashMap<String, ImageBitmap>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean =
                size > MAX_CACHE_ENTRIES
        },
    )

    private const val MAX_ANIMATION_CACHE_ENTRIES = 4

    private val animationCache: MutableMap<String, Optional<List<AnimationFrame>>> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Optional<List<AnimationFrame>>>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Optional<List<AnimationFrame>>>?): Boolean =
                size > MAX_ANIMATION_CACHE_ENTRIES
        },
    )

    /** One lock per animation cache key, so two mounts asking for the same clip decode it once. */
    private val animationDecodeLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()

    private val animationInfoCache: MutableMap<String, Optional<AnimationInfo>> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Optional<AnimationInfo>>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Optional<AnimationInfo>>?): Boolean =
                size > MAX_CACHE_ENTRIES
        },
    )

    fun loadPainter(
        deckId: String,
        src: String,
        assetsRootDir: String? = null,
    ): Painter? {
        val clean = src.trim().removePrefix("/")
        if (clean.isEmpty()) return null
        val cacheKey = assetKey(deckId, clean, assetsRootDir)
        painterCache[cacheKey]?.let { return it }

        return load(deckId, clean, assetsRootDir, { bytes -> bytes?.let { decodeImage(clean, it) } }) { cacheImage(cacheKey, it) }?.painter
    }

    /** Test hook invoked between decoding and checking reload state before caching. */
    @Volatile
    internal var beforeCacheForTest: ((String) -> Unit)? = null

    /**
     * Reads and decodes an asset, then caches it unless the file was reloaded meanwhile: what was read
     * before that is old, and would replace the new image for good.
     */
    private fun <T : Any> load(
        deckId: String,
        clean: String,
        assetsRootDir: String?,
        decode: (ByteArray?) -> T?,
        cache: (T) -> Unit,
    ): T? {
        val asset = tracked(assetKey(deckId, clean, assetsRootDir))
        val reloads = asset.reloads
        val decoded = decode(readAssetBytes(deckId, clean, assetsRootDir)) ?: return null
        beforeCacheForTest?.invoke(clean)
        synchronized(asset) { if (asset.reloads == reloads) cache(decoded) }
        return decoded
    }

    private class DecodedImage(val painter: Painter, val bitmap: ImageBitmap?)

    private fun decodeImage(clean: String, bytes: ByteArray): DecodedImage? =
        if (clean.endsWith(".svg", ignoreCase = true)) {
            createSvgPainter(bytes)?.let { DecodedImage(it, bitmap = null) }
        } else {
            decodeRasterBitmap(bytes)?.let { DecodedImage(BitmapPainter(it), it) }
        }

    private fun cacheImage(cacheKey: String, image: DecodedImage) {
        image.bitmap?.let { bitmapCache[cacheKey] = it }
        painterCache[cacheKey] = image.painter
    }

    /** What is known of an asset's file since it was first loaded or looked for. */
    private class TrackedAsset {
        val version = mutableIntStateOf(0)

        /** The file that the caches hold, or `null` before the first load. */
        var loaded: AssetStamp? = null
            private set

        /** How often the file was reloaded. */
        @Volatile
        var reloads = 0
            private set

        /** The changed file that the last check found. */
        var changedTo: AssetStamp? = null

        @Synchronized
        fun onLoad(stamp: AssetStamp) {
            val known = loaded
            // Two loads saw different files, so the caches may hold either: the next checks reload it.
            loaded = if (known == null || known == stamp) stamp else AssetStamp.Mixed
        }

        @Synchronized
        fun onReload(stamp: AssetStamp) {
            loaded = stamp
            changedTo = null
            reloads++
        }
    }

    private data class AssetStamp(val path: String?, val size: Long, val modified: Long) {
        companion object {
            val Missing = AssetStamp(null, 0L, 0L)
            val Mixed = AssetStamp(null, -1L, -1L)

            fun of(file: File?): AssetStamp = file?.let { AssetStamp(it.path, it.length(), it.lastModified()) } ?: Missing
        }
    }

    private val trackedAssets = java.util.concurrent.ConcurrentHashMap<String, TrackedAsset>()

    private fun assetKey(deckId: String, clean: String, assetsRootDir: String?) = "${assetsRootDir.orEmpty()}|$deckId|$clean"

    private fun tracked(key: String): TrackedAsset = trackedAssets.computeIfAbsent(key) { TrackedAsset() }

    /** See [DocumentImageReloads.count]. */
    val reloadCount = mutableIntStateOf(0)

    /** See [documentImageVersion]. */
    fun version(deckId: String, src: String, assetsRootDir: String?): IntState =
        tracked(assetKey(deckId, src.trim().removePrefix("/"), assetsRootDir)).version

    /** See [DocumentImageReloads.oldImage]. */
    fun oldImage(deckId: String, src: String, assetsRootDir: String?): String? {
        val clean = src.trim().removePrefix("/")
        val asset = trackedAssets[assetKey(deckId, clean, assetsRootDir)] ?: return null
        val loaded = synchronized(asset) { asset.loaded } ?: return null
        return if (loaded == AssetStamp.of(assetFile(deckId, clean, assetsRootDir))) null else "${loaded.size}:${loaded.modified}"
    }

    /**
     * Reloads [src] when its file is not the one that was loaded and two calls in a row found the same
     * new file. Decodes first, then swaps the caches and raises the [version], unless [maySwap] turned
     * false meanwhile. A file that does not decode, or is cut short, leaves the image that was there.
     */
    fun reloadIfChanged(deckId: String, src: String, assetsRootDir: String?, maySwap: () -> Boolean) {
        val clean = src.trim().removePrefix("/")
        val key = assetKey(deckId, clean, assetsRootDir)
        val asset = trackedAssets[key] ?: return
        val loaded = asset.loaded ?: return
        val file = assetFile(deckId, clean, assetsRootDir)
        val stamp = AssetStamp.of(file)
        if (stamp == loaded || stamp != asset.changedTo) {
            asset.changedTo = stamp.takeIf { it != loaded }
            return
        }
        val bytes = file?.let { runCatching { it.readBytes() }.getOrNull() ?: return }
        val image = bytes?.takeIf { isWhole(clean, it) }?.let { decodeImage(clean, it) }
        if (bytes != null && image == null) {
            asset.onReload(stamp)
            return
        }
        val budgets = synchronized(animationCache) { animationCache.keys.filter { it.startsWith("$key|") } }
        val clips = budgets.associateWith { budget -> bytes?.let { decodeFrames(it, budgetFor(budget.substringAfterLast('|').toLong())) } }
        if (!maySwap()) return
        synchronized(asset) {
            if (image != null) {
                cacheImage(key, image)
            } else {
                painterCache.remove(key)
                bitmapCache.remove(key)
            }
            animationInfoCache.remove(key)
            for ((budget, frames) in clips) animationCache[budget] = Optional.ofNullable(frames)
            asset.onReload(stamp)
        }
        // Offscreen scenes handle a state change on the thread that applies it, and must not be disturbed mid-layout.
        OffscreenSceneThread.invokeAndWait {
            Snapshot.withMutableSnapshot {
                asset.version.intValue++
                reloadCount.intValue++
            }
        }
    }

    fun loadImageBitmap(
        deckId: String,
        src: String,
        assetsRootDir: String? = null,
    ): ImageBitmap? {
        val clean = src.trim().removePrefix("/")
        if (clean.isEmpty() || clean.endsWith(".svg", ignoreCase = true)) return null
        val cacheKey = assetKey(deckId, clean, assetsRootDir)
        bitmapCache[cacheKey]?.let { return it }

        return load(deckId, clean, assetsRootDir, { bytes -> bytes?.let(::decodeRasterBitmap) }) { bitmapCache[cacheKey] = it }
    }

    /**
     * Header-only probe of an animated GIF/WebP asset (`null` for stills, other formats, and
     * missing assets). Only `.gif` and `.webp` sources are read, so other images stay untouched.
     */
    fun probeAnimation(deckId: String, src: String, assetsRootDir: String? = null): AnimationInfo? {
        val clean = src.trim().removePrefix("/")
        if (!isAnimatableSource(clean)) return null
        val cacheKey = assetKey(deckId, clean, assetsRootDir)
        animationInfoCache[cacheKey]?.let { return it.orElse(null) }
        return load(deckId, clean, assetsRootDir, { bytes -> Optional.ofNullable(bytes?.let(::probeAnimationBytes)) }) {
            animationInfoCache[cacheKey] = it
        }?.orElse(null)
    }

    /**
     * Decodes every frame of an animated asset within [maxPixels] (the library default when
     * `null`). Returns `null` for stills, missing assets, and animations over the budget, which then
     * render as their first frame. Synchronous: call it off the UI thread for large clips.
     */
    fun loadAnimation(
        deckId: String,
        src: String,
        assetsRootDir: String? = null,
        maxPixels: Long? = null,
    ): List<AnimationFrame>? {
        val cacheKey = animationCacheKey(deckId, src, assetsRootDir, maxPixels) ?: return null
        animationCache[cacheKey]?.let { return it.orElse(null) }
        synchronized(animationDecodeLocks.computeIfAbsent(cacheKey) { Any() }) {
            animationCache[cacheKey]?.let { return it.orElse(null) }
            return decodeAnimation(deckId, src.trim().removePrefix("/"), assetsRootDir, cacheKey, maxPixels)
        }
    }

    /** Frames [loadAnimation] already decoded, without reading or decoding anything. */
    fun cachedAnimation(
        deckId: String,
        src: String,
        assetsRootDir: String? = null,
        maxPixels: Long? = null,
    ): List<AnimationFrame>? =
        animationCacheKey(deckId, src, assetsRootDir, maxPixels)?.let { animationCache[it]?.orElse(null) }

    private fun animationCacheKey(deckId: String, src: String, assetsRootDir: String?, maxPixels: Long?): String? {
        val clean = src.trim().removePrefix("/")
        if (!isAnimatableSource(clean)) return null
        return "${assetKey(deckId, clean, assetsRootDir)}|${budgetFor(maxPixels).maxPixels}"
    }

    /** True when a clip described by [info] decodes within [maxPixels] (or the default budget). */
    fun fitsDecodeBudget(info: AnimationInfo, maxPixels: Long?): Boolean =
        runCatching { budgetFor(maxPixels).check(info.width, info.height, info.frameCount) }.isSuccess

    private fun budgetFor(maxPixels: Long?): AnimationBudget =
        maxPixels?.takeIf { it > 0 }?.let { AnimationBudget(maxPixels = it) } ?: AnimationBudget()

    private fun decodeAnimation(
        deckId: String,
        clean: String,
        assetsRootDir: String?,
        cacheKey: String,
        maxPixels: Long?,
    ): List<AnimationFrame>? = load(
        deckId,
        clean,
        assetsRootDir,
        decode = { bytes -> bytes?.let { Optional.ofNullable(decodeFrames(it, budgetFor(maxPixels))) } },
        cache = { animationCache[cacheKey] = it },
    )?.orElse(null)

    private fun decodeFrames(bytes: ByteArray, budget: AnimationBudget): List<AnimationFrame>? = try {
        decodeAnimatedFrames(bytes, budget)
    } catch (e: InterruptedException) {
        throw e
    } catch (_: AnimationTooLargeException) {
        null
    } catch (_: java.io.IOException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    private fun isAnimatableSource(src: String): Boolean =
        src.endsWith(".gif", ignoreCase = true) || src.endsWith(".webp", ignoreCase = true)

    fun parseContentScale(fit: String?): ContentScale = parseDocumentContentScale(fit)

    /** The file that [src] loads from, or `null` when it is not on disk (missing, or a class path resource). */
    private fun assetFile(deckId: String, src: String, assetsRootDir: String?): File? {
        val candidates = buildList {
            if (!assetsRootDir.isNullOrBlank()) {
                val root = File(assetsRootDir)
                add(File(root, "$deckId.assets/$src"))
                add(File(root, src))
                if (root.name.endsWith(".assets")) {
                    root.parentFile?.let { parent ->
                        add(File(parent, "$deckId.assets/$src"))
                        add(File(parent, src))
                    }
                }
            }
            val decksProp = System.getProperty("ciacola.decks.dir")
            if (!decksProp.isNullOrBlank()) {
                val decksRoot = File(decksProp)
                add(File(decksRoot, "$deckId.assets/$src"))
                add(File(decksRoot, src))
            }
            val directFile = File(src)
            if (directFile.isAbsolute) {
                add(directFile)
            }
        }
        return candidates.firstOrNull { it.isFile }
    }

    private fun readAssetBytes(deckId: String, src: String, assetsRootDir: String?): ByteArray? {
        val file = assetFile(deckId, src, assetsRootDir)
        // Noted before reading, so a change made during the read is found by the next check.
        tracked(assetKey(deckId, src, assetsRootDir)).onLoad(AssetStamp.of(file))
        if (file != null) return runCatching { file.readBytes() }.getOrNull()

        val cpCandidates = listOf(
            "decks/$deckId.assets/$src",
            "$deckId.assets/$src",
            src,
        )
        val loaders = listOfNotNull(
            Thread.currentThread().contextClassLoader,
            DocumentAssetLoader::class.java.classLoader,
        ).distinct()
        for (cp in cpCandidates) {
            for (loader in loaders) {
                val bytes = loader.getResourceAsStream(cp)?.use { it.readBytes() }
                if (bytes != null) return bytes
            }
        }
        return null
    }

    private fun decodeRasterBitmap(bytes: ByteArray): ImageBitmap? = runCatching { decodeStillImage(bytes) }.getOrNull()

    /** False for an image that is cut short: the decoders take what there is of it. */
    private fun isWhole(clean: String, bytes: ByteArray): Boolean = clean.endsWith(".svg", ignoreCase = true) ||
        reachesItsEnd(bytes) && runCatching { Codec.makeFromData(Data.makeFromBytes(bytes)).use { codec -> codec.readPixels().close() } }.isSuccess

    private fun createSvgPainter(bytes: ByteArray): Painter? = runCatching {
        val data = Data.makeFromBytes(bytes)
        val dom = SVGDOM(data)
        val root = dom.root
        val intrinsic = if (root != null) {
            val viewBox = root.viewBox
            if (viewBox != null && viewBox.width > 0f && viewBox.height > 0f) {
                // Skia scales the view box to the root's own width and height, and the painter scales
                // it to the frame. One size for both, or the drawing is scaled twice.
                val width = root.width.pixelsOrNull()
                val height = root.height.pixelsOrNull()
                val size = if (width != null && height != null) Size(width, height) else Size(viewBox.width, viewBox.height)
                root.width = SVGLength(size.width, SVGLengthUnit.PX)
                root.height = SVGLength(size.height, SVGLengthUnit.PX)
                size
            } else {
                val resolved = root.getIntrinsicSize(SVGLengthContext(1920f, 1080f))
                if (resolved.x > 0f && resolved.y > 0f) {
                    Size(resolved.x, resolved.y)
                } else {
                    Size(256f, 256f)
                }
            }
        } else {
            Size(256f, 256f)
        }
        SkiaSvgPainter(dom, intrinsic)
    }.getOrNull()

    /** This length in pixels, or null when the file gives none: a missing size reads as 100%. */
    private fun SVGLength.pixelsOrNull(): Float? =
        value.takeIf { it > 0f && (unit == SVGLengthUnit.NUMBER || unit == SVGLengthUnit.PX) }
}

/**
 * Compose [Painter] backed by Skia's [SVGDOM] supporting arbitrary target sizing and tint filters.
 */
private class SkiaSvgPainter(
    private val dom: SVGDOM,
    override val intrinsicSize: Size,
) : Painter() {
    private var currentAlpha: Float = 1f
    private var currentColorFilter: ColorFilter? = null

    override fun applyAlpha(alpha: Float): Boolean {
        currentAlpha = alpha
        return true
    }

    override fun applyColorFilter(colorFilter: ColorFilter?): Boolean {
        currentColorFilter = colorFilter
        return true
    }

    override fun DrawScope.onDraw() {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            val needsLayer = currentAlpha < 0.999f || currentColorFilter != null
            if (needsLayer) {
                val paint = SkiaPaint().apply {
                    setAlphaf(currentAlpha.coerceIn(0f, 1f))
                    currentColorFilter?.let { cf ->
                        colorFilter = cf.asSkiaColorFilter()
                    }
                }
                try {
                    native.saveLayer(SkiaRect.makeWH(w, h), paint)
                    try {
                        renderDom(native, w, h)
                    } finally {
                        native.restore()
                    }
                } finally {
                    paint.close()
                }
            } else {
                native.save()
                try {
                    renderDom(native, w, h)
                } finally {
                    native.restore()
                }
            }
        }
    }

    private fun renderDom(native: org.jetbrains.skia.Canvas, w: Float, h: Float) {
        synchronized(dom) {
            val iw = intrinsicSize.width
            val ih = intrinsicSize.height
            if (iw > 0f && ih > 0f) {
                dom.setContainerSize(iw, ih)
                native.scale(w / iw, h / ih)
            } else {
                dom.setContainerSize(w, h)
            }
            dom.render(native)
        }
    }
}
