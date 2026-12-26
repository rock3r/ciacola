package dev.sebastiano.ciacola.inspector.visual

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.ZoomNavigation
import dev.sebastiano.ciacola.document.render.resolveDeckTheme
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver

/**
 * Pure, deterministic selection of which slide stills a visual critique must (re)render.
 *
 * Content hashes come from [SegmentPlanner.slideLintCacheKey], which already covers the slide,
 * its resolved theme, referenced palettes, fonts, specimens, asset fingerprints, stage size and
 * the neighbouring beats it can visually depend on. The render size and beat selection are folded
 * into the font-resolver tag, so changing either re-renders everything.
 */
object VisualCapturePlanner {

    /** Version tag folded into every hash; bump when the still renderer's output changes. */
    internal const val RENDERER_TAG: String = "visual-still-v1"

    /**
     * Returns the deck's active theme plus, when the deck declares one, its first theme of the
     * opposite polarity, so critique can look at both dark and light renders.
     */
    fun darkAndLightThemes(document: DeckDocument, activeTheme: String? = null): List<String> {
        val primary = DocumentThemeResolver.resolveActiveThemeName(document, activeTheme)
        val primaryIsLight = resolveDeckTheme(document, primary).isLight
        val opposite = document.themes.keys.firstOrNull { name ->
            name != primary && resolveDeckTheme(document, name).isLight != primaryIsLight
        }
        return listOfNotNull(primary, opposite)
    }

    /** Beat indices of [slideBeatCount] beats that [beats] selects. */
    fun selectedBeats(slideBeatCount: Int, beats: VisualCaptureBeats): List<Int> {
        val count = slideBeatCount.coerceAtLeast(1)
        return when (beats) {
            VisualCaptureBeats.FinalBeat -> listOf(count - 1)
            VisualCaptureBeats.AllBeats -> (0 until count).toList()
        }
    }

    /**
     * Computes the content hash of every selected still, keyed by [SlideStillKey], in deck order
     * (slides, then themes, then beats).
     */
    fun computeContentHashes(
        document: DeckDocument,
        request: VisualCaptureRequest,
        specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
        assetFingerprints: (document: DeckDocument, documentSlideIndex: Int) -> Map<String, String> = { _, _ -> emptyMap() },
    ): LinkedHashMap<SlideStillKey, VisualCaptureTarget> {
        val out = LinkedHashMap<SlideStillKey, VisualCaptureTarget>()
        val tag = "$RENDERER_TAG|${request.width}x${request.height}|${request.beats.name}"
        // A return slide draws its hub's elements, so its still changes when the hub does.
        val drawn = ZoomNavigation.resolveReprises(document)
        var sceneIndex = 0
        document.slides.forEachIndexed { docIndex, slide ->
            if (slide.skipped) return@forEachIndexed
            val fingerprints = assetFingerprints(drawn, docIndex)
            for (theme in request.themeNames.distinct()) {
                val hash = SegmentPlanner.slideLintCacheKey(
                    document = drawn,
                    slideIndex = docIndex,
                    themeName = theme,
                    specimens = specimens,
                    assetFingerprints = fingerprints,
                    fontResolverTag = tag,
                )
                // From the slide as it plays: a return slide has one step, whatever its `beats` list.
                for (beat in selectedBeats(drawn.slides[docIndex].beats.size, request.beats)) {
                    val key = SlideStillKey(slideId = slide.id, beatIndex = beat, themeName = theme)
                    out[key] = VisualCaptureTarget(
                        key = key,
                        documentSlideIndex = docIndex,
                        sceneIndex = sceneIndex,
                        contentHash = hash,
                    )
                }
            }
            sceneIndex++
        }
        return out
    }

    /**
     * Diffs [targets] against [previous]. A still is reused only when the previous manifest has
     * the same render size, the same content hash, and [pngExists] confirms its file is on disk.
     */
    fun plan(
        document: DeckDocument,
        request: VisualCaptureRequest,
        targets: Map<SlideStillKey, VisualCaptureTarget>,
        previous: VisualCaptureManifest?,
        pngExists: (VisualCaptureEntry) -> Boolean,
    ): VisualCapturePlan {
        val sizeMatches = previous != null &&
            previous.deckId == document.id &&
            previous.width == request.width &&
            previous.height == request.height
        val toCapture = ArrayList<VisualCaptureTarget>()
        val reused = ArrayList<VisualCaptureEntry>()
        val changedSlides = LinkedHashSet<String>()
        for ((key, target) in targets) {
            val prior = if (sizeMatches) previous?.entryFor(key) else null
            if (prior != null && prior.contentHash == target.contentHash && pngExists(prior)) {
                reused += prior
            } else {
                toCapture += target
                changedSlides += key.slideId
            }
        }

        val order = document.slides.filterNot { it.skipped }.map { it.id }
        val critique = LinkedHashSet<String>()
        order.forEachIndexed { idx, id ->
            if (id !in changedSlides) return@forEachIndexed
            if (request.includeNeighbors) order.getOrNull(idx - 1)?.let { critique += it }
            critique += id
            if (request.includeNeighbors) order.getOrNull(idx + 1)?.let { critique += it }
        }
        return VisualCapturePlan(
            toCapture = toCapture,
            reused = reused,
            changedSlideIds = order.filter { it in changedSlides },
            critiqueSlideIds = order.filter { it in critique },
        )
    }
}
