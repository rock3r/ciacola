package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.LoupeGlass
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.imageStates
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import org.jetbrains.skia.Image
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min

/**
 * Glass-loupe checks that need the image bytes: a glass lens re-renders vectors and text at its
 * zoom, but bitmaps under it can only be upscaled. `LOUPE_BITMAP_UPSCALED` fires when the lens's
 * highest zoom would show an image above its native resolution (at the 1920×1080 reference
 * output, one slide unit per pixel).
 */
internal object DocumentLoupeLint {
    const val CODE: String = "LOUPE_BITMAP_UPSCALED"

    /** Native pixel size of a source, or `null` when it is missing or not a raster. */
    fun interface SizeProbe {
        fun nativeSize(src: String): Pair<Int, Int>?
    }

    private val sizeCache = ConcurrentHashMap<String, Pair<Int, Int>>()

    /** Reads image headers through [onDisk], falling back to the deck's classpath copy. */
    fun assetProbe(deckId: String, onDisk: (String) -> Path?): SizeProbe = SizeProbe { src ->
        if (src.endsWith(".svg", ignoreCase = true)) return@SizeProbe null
        val path = onDisk(src)
        val key = if (path != null) {
            runCatching { "$path|${Files.size(path)}|${Files.getLastModifiedTime(path).toMillis()}" }.getOrNull()
        } else {
            "classpath:$deckId|$src"
        }
        key?.let(sizeCache::get) ?: run {
            val bytes = path?.let { runCatching { Files.readAllBytes(it) }.getOrNull() }
                ?: DocumentClipLint.readClasspathAsset(deckId, src)
                ?: return@run null
            val size = runCatching { Image.makeFromEncoded(bytes).use { it.width to it.height } }.getOrNull()
            if (size != null && key != null) sizeCache[key] = size
            size
        }
    }

    fun collect(
        slide: SlideSpec,
        slideIndex: Int,
        out: MutableMap<String, DocumentLintIssue>,
        probe: SizeProbe,
    ) {
        for (loupeNode in DocumentThemeResolver.flattenNodes(slide.nodes)) {
            val loupe = loupeNode.loupe ?: continue
            if (!loupe.isGlass) continue
            val zoom = highestZoom(loupeNode)
            if (zoom <= 1.0) continue
            for (node in DocumentThemeResolver.flattenNodes(loupe.children).flatMap { it.imageStates() }) {
                val image = node.image ?: continue
                val (srcW, srcH) = probe.nativeSize(image.src) ?: continue
                val displayScale = displayScale(node, image.fit, srcW, srcH) ?: continue
                val softensAt = 1.0 / displayScale
                if (displayScale * zoom <= 1.0 + 1e-3) continue
                val issue = DocumentLintIssue(
                    id = "loupe:bitmap_upscaled:${slide.id}:${loupeNode.id}:${node.id}",
                    code = CODE,
                    severity = LintSeverity.Warning,
                    source = DocumentLintSource.StaticValidation,
                    slideIndex = slideIndex,
                    slideId = slide.id,
                    nodeId = node.id,
                    title = "Bitmap upscaled under a glass loupe",
                    detail = "Glass loupe '${loupeNode.id}' zooms up to ${fmt(zoom)}×, but image '${node.id}' " +
                        "('${image.src}', ${srcW}x$srcH) runs out of source pixels above ${fmt(softensAt)}×. " +
                        "Use a higher-resolution source, lower maxZoom, or set bitmapSampling to \"nearest\" " +
                        "to show the pixels deliberately.",
                )
                out.putIfAbsent(issue.id, issue)
            }
        }
    }

    /** The loupe's `maxZoom` when set, otherwise the highest `zoom` it has at rest or via `change` builds. */
    internal fun highestZoom(loupeNode: NodeSpec): Double {
        val loupe = loupeNode.loupe ?: return 1.0
        loupe.maxZoom?.let { return it }
        var highest = loupe.resolvedZoom
        for (build in loupeNode.builds) {
            if (build !is Build.Change) continue
            val patch = build.set["loupe"] as? JsonObject ?: continue
            (patch["zoom"] as? JsonPrimitive)?.doubleOrNull?.let { highest = max(highest, it) }
            // A lifted glass lens magnifies by its lift, up to the default ceiling.
            (patch["lift"] as? JsonPrimitive)?.doubleOrNull?.let {
                highest = max(highest, LoupeGlass.zoomForLift(it, loupe.resolvedMaxZoom))
            }
        }
        return highest
    }

    /**
     * Screen pixels per source pixel at rest: the node's frame (in slide units, one per pixel at the
     * reference output) fitted like `Image(contentScale)`. A node without a frame shows the image
     * at its intrinsic size.
     */
    internal fun displayScale(node: NodeSpec, fit: String?, srcW: Int, srcH: Int): Double? {
        if (srcW <= 0 || srcH <= 0) return null
        val frameW = node.frame?.w
        val frameH = node.frame?.h
        val w = frameW ?: frameH?.let { it * srcW / srcH } ?: srcW.toDouble()
        val h = frameH ?: frameW?.let { it * srcH / srcW } ?: srcH.toDouble()
        val sx = w / srcW
        val sy = h / srcH
        return when (fit?.lowercase(Locale.US)) {
            "cover", "fill" -> max(sx, sy)
            "fitwidth" -> sx
            "fitheight" -> sy
            "none" -> 1.0
            else -> min(sx, sy)
        }
    }

    private fun fmt(value: Double): String = "%.2f".format(Locale.US, value).trimEnd('0').trimEnd('.')
}
