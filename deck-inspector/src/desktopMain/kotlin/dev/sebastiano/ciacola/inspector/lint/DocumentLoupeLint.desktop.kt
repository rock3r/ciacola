package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.LoupeBitmapSampling
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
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
 * output, one slide unit per pixel). A lens with `bitmapSampling` `"nearest"` shows the pixels on
 * purpose, so its zoom does not count.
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
            if (highestZoom(loupeNode) <= 1.0) continue
            for ((node, beats) in DocumentThemeResolver.flattenNodes(loupe.children).flatMap(::drawnStates)) {
                val image = node.image ?: continue
                val zoom = shownSpans(node, beats, slide.beats.lastIndex.coerceAtLeast(0)).maxOfOrNull { highestZoom(loupeNode, it) } ?: continue
                // Without a zoom on these beats, the lens is gone or does not magnify.
                if (zoom <= 1.0) continue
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
                    title = "Image looks soft under a glass loupe",
                    detail = "Glass loupe '${loupeNode.id}' zooms up to ${fmt(zoom)}×, but image '${node.id}' " +
                        "('${image.src}', ${srcW}x$srcH) looks soft above ${fmt(softensAt)}×. " +
                        "Use an image with more pixels, or lower Max zoom of the loupe. " +
                        "To show the pixels on purpose, set Bitmaps of the loupe to Nearest.",
                )
                out.putIfAbsent(issue.id, issue)
            }
        }
    }

    /**
     * [node] as it starts, then after each later `change` build, with the beats that show it. A change
     * can swap the image or resize its frame, and both decide how far the image is upscaled. A state
     * also counts on the beat of the next change, which starts from it. Empty without an image.
     */
    private fun drawnStates(node: NodeSpec): List<Pair<NodeSpec, IntRange>> {
        if (node.image == null) return emptyList()
        val changes = node.builds.withIndex().filter { it.value is Build.Change && it.value.beat > 0 }.sortedBy { it.value.beat }
        // A patch that does not decode is reported as SET_INVALID_PATCH by the build checks.
        val start = runCatching { JsonMergePatch.resolveNodeAtBeat(node, 0) }.getOrDefault(node)
        val states = listOf(0 to start) + changes.mapNotNull { (index, build) ->
            runCatching { build.beat to JsonMergePatch.resolveNodeAfterBuild(node, index) }.getOrNull()
        }
        return states.mapIndexed { i, (beat, state) -> state to beat..(states.getOrNull(i + 1)?.first ?: Int.MAX_VALUE) }
    }

    /**
     * The parts of [beats] up to [lastBeat] in which [node] is on the slide. The step on which it enters or
     * leaves counts, because the slide shows it for a part of that step.
     */
    private fun shownSpans(node: NodeSpec, beats: IntRange, lastBeat: Int): List<IntRange> {
        if (node.builds.none { it is Build.Enter || it is Build.Exit }) return listOf(beats)
        val spans = mutableListOf<IntRange>()
        for (beat in beats.first..minOf(beats.last, lastBeat)) {
            val isShown = JsonMergePatch.isNodePresentAtBeat(node, beat) ||
                node.builds.any { it.beat == beat && (it is Build.Enter || it is Build.Exit) }
            if (!isShown) continue
            val open = spans.lastOrNull()?.takeIf { it.last == beat - 1 }
            if (open != null) spans.removeAt(spans.lastIndex)
            spans.add((open?.first ?: beat)..beat)
        }
        return spans
    }

    /**
     * The highest zoom the lens can reach with smooth bitmaps while it is on the slide: its `maxZoom`
     * when set, otherwise its `zoom`, which stops at the default `maxZoom`. A node's builds on one beat
     * run in list order, so a lens can show a zoom for only part of a beat. Only the zooms on [beats]
     * count, with the zoom that the lens has when the first of them starts.
     */
    internal fun highestZoom(loupeNode: NodeSpec, beats: IntRange = 0..Int.MAX_VALUE): Double {
        var visible = loupeNode.builds.none { it is Build.Enter }
        // The changes of beat 0 do not play: together they are how the lens starts.
        val atStart = runCatching { JsonMergePatch.resolveNodeAtBeat(loupeNode, 0) }.getOrDefault(loupeNode)
        var highest = if (0 in beats && visible && isSmoothOn(loupeNode, 0)) zoomCeiling(atStart) else 1.0
        val restBefore = beats.first - 1
        if (restBefore >= 0 && JsonMergePatch.isNodePresentAtBeat(loupeNode, restBefore) && isSmoothOn(loupeNode, restBefore)) {
            runCatching { JsonMergePatch.resolveNodeAtBeat(loupeNode, restBefore) }.onSuccess { highest = max(highest, zoomCeiling(it)) }
        }
        val builds = loupeNode.builds.withIndex().sortedBy { it.value.beat }
        for ((position, indexedBuild) in builds.withIndex()) {
            val (index, build) = indexedBuild
            if (build is Build.Enter) visible = true
            if (build is Build.Exit) visible = false
            if (!visible || build.beat !in beats) continue
            // The renderer keeps the sampling of the beat before while the builds of a beat play. The
            // beat's own sampling starts when they end, with the zoom that the last build leaves.
            val isLastOnBeat = builds.getOrNull(position + 1)?.value?.beat != build.beat
            val showsSmooth = isSmoothOn(loupeNode, max(build.beat - 1, 0)) || (isLastOnBeat && isSmoothOn(loupeNode, build.beat))
            if (!showsSmooth) continue
            // A patch that does not decode is reported as SET_INVALID_PATCH by the build checks.
            runCatching { if (build.beat == 0) atStart else JsonMergePatch.resolveNodeAfterBuild(loupeNode, index) }
                .onSuccess { highest = max(highest, zoomCeiling(it)) }
        }
        return highest
    }

    /** Whether the lens rests on [beat] with smooth bitmaps, which is also the answer when a change does not decode. */
    private fun isSmoothOn(loupeNode: NodeSpec, beat: Int): Boolean {
        val settled = runCatching { JsonMergePatch.resolveNodeAtBeat(loupeNode, beat) }.getOrNull()
        return settled?.loupe?.bitmapSampling != LoupeBitmapSampling.NEAREST
    }

    private fun zoomCeiling(loupeNode: NodeSpec): Double =
        loupeNode.loupe?.let { it.maxZoom ?: min(it.resolvedZoom, it.resolvedMaxZoom) } ?: 1.0

    /**
     * Screen pixels per source pixel at rest: the node's frame (in slide units, one per pixel at the
     * reference output) fitted like `Image(contentScale)`. A node without a frame shows the image
     * at its intrinsic size. With only one side in the frame, an image that fits inside is never enlarged.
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
            else -> if (frameW == null || frameH == null) min(1.0, min(sx, sy)) else min(sx, sy)
        }
    }

    private fun fmt(value: Double): String = "%.2f".format(Locale.US, value).trimEnd('0').trimEnd('.')
}
