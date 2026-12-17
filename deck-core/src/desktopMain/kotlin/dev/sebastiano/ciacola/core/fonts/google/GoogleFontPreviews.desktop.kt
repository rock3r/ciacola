package dev.sebastiano.ciacola.core.fonts.google

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontFamily
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image
import org.slf4j.LoggerFactory

/**
 * One decoded preview: a white alpha mask, drawn at [scale] pixels for each dp. Tint it with the
 * content colour when it is drawn.
 */
class GoogleFontPreview(val bitmap: ImageBitmap, val scale: Float) {
    val widthDp: Float
        get() = bitmap.width / scale

    val heightDp: Float
        get() = bitmap.height / scale

    /** The memory that the decoded pixels take, for the memory budget. */
    internal val byteCount: Long
        get() = bitmap.width.toLong() * bitmap.height * BYTES_PER_PIXEL

    private companion object {
        const val BYTES_PER_PIXEL = 4
    }
}

/**
 * Preview images of Google Fonts families for the font browser, kept as PNG files in
 * `<cacheDir>/font-previews/v<version>/<slug>.png` and as decoded images in a bounded memory cache.
 *
 * On a miss, [load] fetches a tiny subset of the family through [subsets], draws it with
 * [GoogleFontPreviewRasterizer] and writes only the PNG. The subset font is never written to disk.
 * A family that fails to download is not asked for again for [retryAfter], so a list scrolled
 * offline does not repeat requests. A family that cannot show its own name (missing glyphs, or not
 * served by Google Fonts) is not asked for again in this session.
 *
 * [memoryBudgetBytes] bounds the decoded images in memory. The least recently used image goes
 * first; its PNG stays on disk.
 */
class GoogleFontPreviews(
    private val subsets: GoogleFontPreviewSubsetSource,
    cacheDir: Path = CiacolaAppPaths.current().cacheDir,
    private val memoryBudgetBytes: Long = DEFAULT_MEMORY_BUDGET_BYTES,
    private val retryAfter: Duration = Duration.ofMinutes(2),
    private val nanoTime: () -> Long = System::nanoTime,
) {
    /**
     * The folder that holds one PNG per family. It is named after [FORMAT_VERSION], so a change to
     * how previews are drawn starts a new folder and never shows a PNG drawn the old way.
     */
    val previewsDir: Path = cacheDir.resolve(PREVIEWS_DIR_NAME).resolve("v$FORMAT_VERSION")

    private val memory = LinkedHashMap<String, GoogleFontPreview>(64, 0.75f, true)
    private var memoryBytes = 0L
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val unavailable = ConcurrentHashMap.newKeySet<String>()
    private val locks = ConcurrentHashMap<String, Any>()
    private val warmedUp = AtomicBoolean(false)

    /**
     * Prepares the network for the first [load], with no request: it builds the HTTP client, so
     * the first preview does not wait for it. Only the first call does anything. A font browser
     * calls it when it opens. Blocks: call it off the UI thread.
     */
    fun warmUp() {
        if (!warmedUp.compareAndSet(false, true)) return
        runCatching { subsets.warmUp() }.onFailure { logger.debug("Could not prepare the preview downloads: {}", it.message) }
    }

    /** The preview of [family] when it is in memory. Cheap: safe to call during composition. */
    fun memoryCached(family: GoogleFontFamily): GoogleFontPreview? {
        val slug = slugOf(family) ?: return null
        return synchronized(memory) { memory[slug] }
    }

    /** The preview of [family] from memory or from its PNG file, with no network. Blocks on disk. */
    fun cached(family: GoogleFontFamily): GoogleFontPreview? {
        val slug = slugOf(family) ?: return null
        synchronized(memory) { memory[slug] }?.let { return it }
        return synchronized(lockOf(slug)) { readFromDisk(slug) }
    }

    /**
     * The preview of [family], downloading and drawing it when no cached copy exists. Returns
     * `null` when there is no preview to show: offline, a network error, or a family that cannot
     * be previewed. It never throws for those cases. Blocks: call it off the UI thread.
     */
    fun load(family: GoogleFontFamily): GoogleFontPreview? {
        val slug = slugOf(family) ?: return null
        synchronized(memory) { memory[slug] }?.let { return it }
        synchronized(lockOf(slug)) {
            readFromDisk(slug)?.let { return it }
            if (slug in unavailable) return null
            failedAt[slug]?.let { last -> if (nanoTime() - last < retryAfter.toNanos()) return null }
            val text = previewText(family)
            val png = try {
                subsets.fetch(family, text)?.let { GoogleFontPreviewRasterizer.rasterize(it, text) }
            } catch (error: IOException) {
                failedAt[slug] = nanoTime()
                logger.debug("No preview for {}: {}", family.family, error.message)
                return null
            } catch (error: RuntimeException) {
                logger.debug("No preview for {}: {}", family.family, error.message)
                null
            }
            failedAt.remove(slug)
            val preview = png?.let(::decode)
            if (png == null || preview == null) {
                unavailable += slug
                return null
            }
            runCatching {
                createDirectories(previewsDir)
                writeFile(GoogleFontsPathGuard.resolveInside(previewsDir, "$slug.png"), png)
            }.onFailure { logger.debug("Could not keep the preview of {}: {}", family.family, it.message) }
            remember(slug, preview)
            return preview
        }
    }

    /** The PNG file of [family], whether or not it exists. */
    fun previewFile(family: GoogleFontFamily): Path? = slugOf(family)?.let { previewsDir.resolve("$it.png") }

    private fun readFromDisk(slug: String): GoogleFontPreview? {
        val file = runCatching { GoogleFontsPathGuard.resolveInside(previewsDir, "$slug.png") }.getOrNull() ?: return null
        if (!GoogleFontsPathGuard.isPlainFile(file)) return null
        val bytes = runCatching { Files.readAllBytes(file) }.getOrNull() ?: return null
        val preview = decode(bytes)
        if (preview == null) {
            runCatching { Files.deleteIfExists(file) }
            return null
        }
        remember(slug, preview)
        return preview
    }

    private fun remember(slug: String, preview: GoogleFontPreview) {
        synchronized(memory) {
            memory.put(slug, preview)?.let { memoryBytes -= it.byteCount }
            memoryBytes += preview.byteCount
            val entries = memory.entries.iterator()
            while (memoryBytes > memoryBudgetBytes && memory.size > 1 && entries.hasNext()) {
                val eldest = entries.next()
                if (eldest.key == slug) continue
                memoryBytes -= eldest.value.byteCount
                entries.remove()
            }
        }
    }

    private fun lockOf(slug: String): Any = locks.computeIfAbsent(slug) { Any() }

    companion object {
        const val PREVIEWS_DIR_NAME: String = "font-previews"
        /** The version of the PNG drawing. Raise it when [GoogleFontPreviewRasterizer] changes its output. */
        const val FORMAT_VERSION: Int = 2
        const val DEFAULT_MEMORY_BUDGET_BYTES: Long = 24L shl 20

        private val logger = LoggerFactory.getLogger(GoogleFontPreviews::class.java)

        /** The text each preview shows: the family name, as a font menu does. */
        fun previewText(family: GoogleFontFamily): String = family.family.trim()

        private fun slugOf(family: GoogleFontFamily): String? = runCatching { GoogleFontsPathGuard.requireSlug(family.slug) }.getOrNull()

        /** Decodes PNG [bytes] into an immutable image, or `null` when they are not a usable PNG. */
        internal fun decode(bytes: ByteArray): GoogleFontPreview? = runCatching {
            Image.makeFromEncoded(bytes).use { image ->
                if (image.width <= 0 || image.height <= 0) return@runCatching null
                val bitmap = Bitmap.makeFromImage(image)
                bitmap.setImmutable()
                GoogleFontPreview(bitmap.asComposeImageBitmap(), GoogleFontPreviewRasterizer.SCALE)
            }
        }.getOrNull()

        /** The previews of the running app, kept in [CiacolaAppPaths]'s cache folder. */
        val shared: GoogleFontPreviews by lazy {
            GoogleFontPreviews(
                GoogleFontPreviewSubsetSource(
                    HttpGoogleFontsTransport(connectTimeout = Duration.ofSeconds(5), requestTimeout = Duration.ofSeconds(15)),
                ),
            )
        }
    }
}
