package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.animation.AnimationBudget
import dev.sebastiano.ciacola.animation.AnimationInfo
import dev.sebastiano.ciacola.animation.probeAnimation
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.imageStates
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Image checks that need the asset bytes: files that are not an image, playback builds or clip fields on a
 * missing or non-animated source, and animations whose decode budget would leave only the first frame.
 */
internal object DocumentClipLint {
    /** What lint knows about an image source. */
    sealed interface ClipSource {
        data object Missing : ClipSource

        /** The file is there, but it does not decode, so the slide does not show it. */
        data object Unreadable : ClipSource
        data object Still : ClipSource

        /** An SVG file that the slide shows without [parts]. */
        data class StillWithout(val parts: SvgPartsNotShown) : ClipSource
        data class Animated(val info: AnimationInfo) : ClipSource
    }

    /** Probes keyed by file path, size and modification time (or classpath entry), so a lint pass reads each clip once. */
    private val probeCache = ConcurrentHashMap<String, ClipSource>()

    /**
     * Probes a deck's image sources: the file [onDisk] resolves, else the classpath copy that
     * packaged decks ship with. Missing sources are not cached, so a file added later is found.
     */
    fun assetProbe(deckId: String, onDisk: (String) -> Path?): (String) -> ClipSource = { src ->
        val path = onDisk(src)
        val key = if (path != null) {
            runCatching { "$path|${Files.size(path)}|${Files.getLastModifiedTime(path).toMillis()}" }.getOrNull()
        } else {
            "classpath:$deckId|$src"
        }
        key?.let(probeCache::get) ?: run {
            val bytes = path?.let { runCatching { Files.readAllBytes(it) }.getOrNull() } ?: readClasspathAsset(deckId, src)
            val source = when {
                bytes == null -> ClipSource.Missing
                else -> probeAnimation(bytes)?.let(ClipSource::Animated)
                    ?: stillSource(src, bytes)
            }
            if (key != null && source != ClipSource.Missing) probeCache[key] = source
            source
        }
    }

    private fun stillSource(src: String, bytes: ByteArray): ClipSource {
        if (!isReadableImage(src, bytes)) return ClipSource.Unreadable
        val partsNotShown = if (isSvg(src)) svgPartsNotShown(bytes) else null
        return partsNotShown?.let(ClipSource::StillWithout) ?: ClipSource.Still
    }

    fun collect(
        slide: SlideSpec,
        slideIndex: Int,
        out: MutableMap<String, DocumentLintIssue>,
        probe: (String) -> ClipSource,
    ) {
        collectImageFileIssues(slide, slideIndex, out, probe)
        for (node in DocumentThemeResolver.flattenNodes(slide.nodes)) {
            val images = node.imageStates().mapNotNull { it.image }
            // The deck only animates .gif/.webp sources, whatever the bytes of the others are.
            val sources = images.map { it.src }.distinct().associateWith { src ->
                val animatable = src.endsWith(".gif", ignoreCase = true) || src.endsWith(".webp", ignoreCase = true)
                if (animatable) probe(src) else ClipSource.Still
            }
            val everAnimated = sources.values.any { it is ClipSource.Animated }
            // A playback build plays the image that shows at its beat.
            val played = node.builds.filterIsInstance<Build.Playback>()
                .mapNotNullTo(HashSet()) { runCatching { JsonMergePatch.resolveNodeAtBeat(node, it.beat) }.getOrNull()?.image?.src }
            for (image in images) {
                // The first image keeps the plain id, so hidden issues stay hidden.
                val idSuffix = if (image.src == images.first().src) "" else ":${image.src}"
                fun warn(code: String, title: String, detail: String) {
                    val issue = DocumentLintIssue(
                        id = "clip:${code.lowercase(Locale.US)}:${slide.id}:${node.id}$idSuffix",
                        code = code,
                        severity = LintSeverity.Warning,
                        source = DocumentLintSource.StaticValidation,
                        slideIndex = slideIndex,
                        slideId = slide.id,
                        nodeId = node.id,
                        title = title,
                        detail = detail,
                    )
                    out.putIfAbsent(issue.id, issue)
                }
                when (val source = sources.getValue(image.src)) {
                    ClipSource.Missing -> if (image.src in played) {
                        warn(
                            "CLIP_SOURCE_MISSING",
                            "Playback animations target a missing image",
                            "Node '${node.id}' has playback animations but '${image.src}' was not found.",
                        )
                    }
                    // Reported once for the element, whatever its playback settings are.
                    ClipSource.Unreadable -> Unit
                    ClipSource.Still, is ClipSource.StillWithout -> {
                        // A swap keeps the clip fields, so they are fine as long as another image uses them.
                        val unusedClipFields = !everAnimated && image.copy(fit = null, tint = null) != ImagePayload(image.src)
                        if (image.src in played || unusedClipFields) {
                            warn(
                                "CLIP_SOURCE_NOT_ANIMATED",
                                "Playback settings on a still image",
                                "Node '${node.id}' has playback animations or clip settings, but '${image.src}' is not an animated GIF or WebP.",
                            )
                        }
                    }
                    is ClipSource.Animated -> overBudgetDetail(image, source.info)?.let { detail ->
                        warn("CLIP_OVER_BUDGET", "Animated image is too large to play", detail)
                    }
                }
            }
        }
    }

    /** Why [image] shows only its first frame, or `null` when it fits its decode budget. */
    private fun overBudgetDetail(image: ImagePayload, info: AnimationInfo): String? {
        val budget = AnimationBudget(maxPixels = image.maxPixels?.takeIf { it > 0 } ?: AnimationBudget().maxPixels)
        return when {
            info.width > budget.maxSidePx || info.height > budget.maxSidePx ->
                "'${image.src}' is ${info.width}x${info.height}, and Studio plays a clip only up to ${budget.maxSidePx} px on each side. " +
                    "Studio shows only its first frame. Make the clip smaller."
            info.totalPixels > budget.maxPixels ->
                "'${image.src}' is ${info.width}x${info.height} with ${info.frameCount} frames. That is ${info.totalPixels} pixels, " +
                    "and Studio plays at most ${budget.maxPixels} here. Studio shows only its first frame. Make the clip smaller or shorter, " +
                    "or set image.maxPixels in the deck file to at least ${info.totalPixels}."
            else -> null
        }
    }

    fun readClasspathAsset(deckId: String, src: String): ByteArray? {
        val clean = src.trim().removePrefix("/")
        if (clean.isEmpty()) return null
        val loaders = listOfNotNull(
            Thread.currentThread().contextClassLoader,
            DocumentClipLint::class.java.classLoader,
        ).distinct()
        for (cp in listOf("decks/$deckId.assets/$clean", "$deckId.assets/$clean", clean)) {
            for (loader in loaders) {
                loader.getResourceAsStream(cp)?.use { return it.readBytes() }
            }
        }
        return null
    }
}
