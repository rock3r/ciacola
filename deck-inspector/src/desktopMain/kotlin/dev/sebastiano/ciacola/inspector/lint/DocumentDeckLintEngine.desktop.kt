package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.CrossSlideGeometry
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.hidesRepeatOriginal
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DocumentIssue
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.imageSources
import dev.sebastiano.ciacola.document.render.DocumentImageReloads
import dev.sebastiano.ciacola.document.zoomedSlides
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import java.awt.EventQueue
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield

/** Reduced resolution for pixel-fallback contrast audits (16x fewer pixels than 1920x1080). */
const val LINT_AUDIT_WIDTH: Int = 480
const val LINT_AUDIT_HEIGHT: Int = 270
const val DEFAULT_LINT_SLICE_BUDGET_MS: Double = 8.0

enum class DocumentLintSource {
    StaticValidation,
    StaticContrast,
    PixelContrast480x270,
    Layout,
    CrossSlide,
    Provenance,
    TodoVideo,
    StructuralInsight,
    CopyInsight,
    PlaybackPerformance,
    VisualInsight,
}

@Immutable
data class DocumentLintIssue(
    val id: String,
    val code: String,
    val severity: LintSeverity,
    val source: DocumentLintSource,
    val slideIndex: Int,
    val slideId: String,
    val beatIndex: Int = 0,
    val nodeId: String? = null,
    val themeName: String? = null,
    val title: String,
    val detail: String,
    val stageBounds: Rect = Rect.Zero,
    val evaluatedContentFingerprint: String? = null,
    /** Ids of the quick fixes this issue offers beyond its code's own (see [lintFixOptions]), best first. */
    val fixes: List<String> = emptyList(),
)

@Immutable
data class DocumentDeckLintStats(
    val slidesAudited: Int = 0,
    val beatsAudited: Int = 0,
    val cacheHits: Int = 0,
    val cacheMisses: Int = 0,
    val staticContrastChecks: Int = 0,
    val pixelContrastRenders: Int = 0,
    val unknownContrastCount: Int = 0,
    val themeDeduplicatedSlides: Int = 0,
    val sliceDurationsMs: List<Double> = emptyList(),
    val totalDurationMs: Double = 0.0,
    val estimatedCacheMemoryBytes: Long = 0L,
    /** CPU time of each slice in [sliceDurationsMs]; see [LintSliceRecorder]. Empty if unmeasured. */
    val sliceCpuDurationsMs: List<Double> = emptyList(),
) {
    val p95UiSliceMs: Double get() = p95Of(sliceDurationsMs)

    /** The p95 of [sliceCpuDurationsMs]; 0 when CPU time is not measured. */
    val p95UiSliceCpuMs: Double get() = p95Of(sliceCpuDurationsMs)

    val maxUiSliceMs: Double
        get() = sliceDurationsMs.maxOrNull() ?: 0.0
}

@Immutable
data class DocumentLintReport(
    val issues: List<DocumentLintIssue>,
    val stats: DocumentDeckLintStats,
    /** From a check of one slide: the static findings on every slide (see [staticIssuesOnSlides]). */
    val staticIssuesOnSlides: List<DocumentLintIssue> = emptyList(),
)

/**
 * Fast, cached, time-sliced, cancellable DeckLint engine.
 *
 * Key properties:
 * - Static validation + `todo.video` + cross-slide flow-ancestor checks + external-edit provenance +
 *   code natural-size overflow checks.
 * - **Static contrast fast-path:** computes WCAG 2.1 contrast analytically in `< 0.1 ms`
 *   with ZERO pixel readback for eligible text nodes.
 * - **Real `480x270` UI-thread pixel fallback:** renders the actual slide through
 *   [buildDocumentStoryboard] in an isolated [RenderSession.forStill] inside one shared (all engines)
 *   `ImageComposeScene(480, 270, Density(0.5f))` with text glyphs made transparent so real images,
 *   gradients, shapes, surfaces, and live SkSL/Jewel specimens are sampled accurately — reporting
 *   `CONTRAST_UNKNOWN` whenever a backdrop cannot be rendered or resolved (never inventing colors).
 * - **Smart theme deduplication:** skips redundant theme audits ONLY when the slide's fully
 *   resolved node styles hash identically under both themes.
 * - **Per-slide content-addressed cache:** keyed by `SegmentPlanner.slideLintCacheKey(...)`
 *   including referenced asset content fingerprints (`size:mtime:sha256`) and font resolver key.
 */
class DocumentDeckLintEngine(
    val specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
    val effects: BuildEffectRegistry = BuildEffectRegistry.Standard,
    internal val fontResolverTag: String = "default",
    internal val maxCacheEntries: Int = 1_024,
    /** Memory for kept backdrop renders (see [LintBackdropRenderCache]); 0 renders every state again. */
    renderCacheMaxBytes: Long = DEFAULT_LINT_RENDER_CACHE_BYTES,
    /** Finds specimen shaders that the GPU cannot draw (see [MetalSkslDrawProbe]). */
    internal val shaderDrawProbe: SkslDrawProbe = MetalSkslDrawProbe,
) : AutoCloseable {

    private data class CachedSlideResult(
        val issues: List<DocumentLintIssue>,
        val staticContrastChecks: Int,
        val pixelContrastRenders: Int,
        val unknownContrastCount: Int,
        val deckWideSummary: DocumentDeckStructuralInsights.DeckWideSlideSummary? = null,
    )

    private data class AssetStatCacheEntry(
        val size: Long,
        val mtimeMs: Long,
        val fingerprint: String,
    )

    private data class CachedDeckWideSummary(
        val key: DeckWideSummaryKey,
        val summary: DocumentDeckStructuralInsights.DeckWideSlideSummary,
    )

    private data class DeckWideSummarySnapshot(
        val deckId: String,
        val themeName: String,
        val summariesBySlideId: LinkedHashMap<String, CachedDeckWideSummary>,
    )

    private val slideCache = LinkedHashMap<String, CachedSlideResult>(256, 0.75f, true)
    // Concurrent: the controller reads asset fingerprints on the UI thread while a slide check runs.
    private val assetStatCache = ConcurrentHashMap<Path, AssetStatCacheEntry>()
    private val backdropRenderer = DocumentDeckLintBackdropRenderer(specimens, renderCacheMaxBytes) { doc, deckDir, assetsDir ->
        drawnAssetFingerprints(deckDir, doc, slideIndex = 0, assetsDir)
    }
    private var lastFullDeckSummarySnapshot: DeckWideSummarySnapshot? = null

    fun clearCache() {
        slideCache.clear()
        assetStatCache.clear()
        backdropRenderer.clearCache()
        lastFullDeckSummarySnapshot = null
    }

    fun cacheEntryCount(): Int = slideCache.size

    /** Hits, misses and size of the backdrop render cache since this engine was created. */
    fun renderCacheStats(): LintRenderCacheStats = backdropRenderer.cacheStats()

    fun estimateCacheMemoryBytes(): Long {
        var bytes = 64L * slideCache.size
        for ((key, value) in slideCache) {
            bytes += key.length * 2L + 48L
            for (issue in value.issues) {
                bytes += 160L + (issue.id.length + issue.title.length + issue.detail.length) * 2L
            }
        }
        // The 480x270 bitmaps (~518 KB each) and the kept backdrop renders, which hold no documents. Not counted:
        // the deck-wide summary snapshot, which refers to the slides of the last fully checked document only.
        return bytes + backdropRenderer.estimatedBytes()
    }

    /**
     * Audits a single slide across [themeNames] (defaults to the document's active theme).
     * Designed to complete well within a `<= 300 ms` interactive budget.
     */
    suspend fun lintSingleSlide(
        document: DeckDocument,
        slideIndex: Int,
        themeNames: List<String> = listOf(DocumentThemeResolver.resolveActiveThemeName(document)),
        deckDir: Path? = null,
        assetsDir: Path? = null,
        externalEditWarnings: List<DocumentIssue> = emptyList(),
        ignoreStore: InsightsIgnoreStore? = null,
        includeStructuralInsights: Boolean = true,
        reevaluateDeckWideContext: Boolean = false,
    ): DocumentLintReport {
        val startNs = System.nanoTime()
        if (slideIndex !in document.slides.indices) {
            return DocumentLintReport(emptyList(), DocumentDeckLintStats())
        }
        val slide = document.slides[slideIndex]
        val resolvedThemes = themeNames.ifEmpty { listOf(DocumentThemeResolver.resolveActiveThemeName(document)) }.distinct()

        val allIssues = LinkedHashMap<String, DocumentLintIssue>()
        var cacheHits = 0
        var cacheMisses = 0
        var staticChecks = 0
        var pixelRenders = 0
        var unknownCount = 0
        var dedupCount = 0

        val assetExistsFn = buildAssetExistsFn(document.id, deckDir, assetsDir)
        val staticIssues = staticDeckIssues(document, assetExistsFn, deckDir, onlySlideId = slide.id)
        for (docIssue in staticIssues) {
            // Deck-wide findings (an undeclared theme font) affect every slide, so a slide check lists them too.
            if (docIssue.slideIndexIn(document) == slideIndex || docIssue.isDeckWide()) {
                val mapped = mapDocumentIssue(docIssue, document, defaultSlideIndex = slideIndex)
                allIssues.putIfAbsent(mapped.id, mapped)
            }
        }
        collectTodoVideoIssues(slide, slideIndex, allIssues)
        DocumentClipLint.collect(slide, slideIndex, allIssues, clipAssetReader(document.id, deckDir, assetsDir))
        DocumentLoupeLint.collect(slide, slideIndex, allIssues, loupeImageProbe(document.id, deckDir, assetsDir))
        DocumentConnectorLint.collect(slide, slideIndex, allIssues)
        collectCrossSlideIssuesForNeighbor(document, slideIndex, allIssues)
        for (ext in externalEditWarnings) {
            if (ext.slideIndexIn(document) == slideIndex) {
                val mapped = mapDocumentIssue(ext, document, defaultSlideIndex = slideIndex, source = DocumentLintSource.Provenance)
                allIssues.putIfAbsent(mapped.id, mapped)
            }
        }

        val deckBgTag = DocumentDeckStructuralInsights.deckBackgroundColorStats(document).cacheTag
        val lintCacheTag = "$fontResolverTag|$deckBgTag"
        val fingerprints = drawnAssetFingerprints(deckDir, document, slideIndex, assetsDir)
        val seenResolvedHashes = HashSet<String>()
        var targetSlideSummary: CachedDeckWideSummary? = null

        for (themeName in resolvedThemes) {
            currentCoroutineContext().ensureActive()
            val styleHash = DocumentDeckLintLayout.computeResolvedSlideStyleHash(slide, document, themeName)
            if (!seenResolvedHashes.add(styleHash)) {
                dedupCount++
                if (includeStructuralInsights) {
                    DocumentDeckStructuralInsights.evaluateThemeTokenBypassForSlide(document, slide, slideIndex, themeName)
                        .forEach { allIssues.putIfAbsent(it.id, it) }
                }
                continue
            }
            val cacheKey = SegmentPlanner.slideLintCacheKey(
                document = document,
                slideIndex = slideIndex,
                themeName = themeName,
                specimens = specimens,
                assetFingerprints = fingerprints,
                fontResolverTag = lintCacheTag,
            )
            val cached = slideCache[cacheKey]
            val result = if (cached != null) {
                cacheHits++
                cached
            } else {
                cacheMisses++
                val computed = computeSlideVisualAndLayoutLint(
                    document = document,
                    slide = slide,
                    slideIndex = slideIndex,
                    themeName = themeName,
                    deckDir = deckDir,
                    assetsDir = assetsDir,
                )
                putCachedSlide(cacheKey, computed)
                computed
            }
            if (targetSlideSummary == null && result.deckWideSummary != null) {
                val activeTheme = DocumentThemeResolver.resolveActiveThemeName(document)
                if (themeName == activeTheme || activeTheme !in resolvedThemes) {
                    val summaryKey = DocumentDeckLintAssets.slideDeckWideSummaryKey(
                        document = document,
                        slide = slide,
                        themeName = themeName,
                    )
                    targetSlideSummary = CachedDeckWideSummary(summaryKey, result.deckWideSummary.copy(slideIndex = slideIndex))
                }
            }
            staticChecks += result.staticContrastChecks
            pixelRenders += result.pixelContrastRenders
            unknownCount += result.unknownContrastCount
            for (issue in result.issues) {
                if (includeStructuralInsights || issue.source != DocumentLintSource.StructuralInsight) {
                    val rebased = if (issue.slideIndex == slideIndex) issue else issue.copy(slideIndex = slideIndex)
                    allIssues.putIfAbsent(rebased.id, rebased)
                }
            }
        }
        if (includeStructuralInsights) {
            val activeTheme = DocumentThemeResolver.resolveActiveThemeName(document)
            val primaryTheme = if (activeTheme in resolvedThemes) activeTheme else (resolvedThemes.firstOrNull() ?: activeTheme)
            val snapshot = lastFullDeckSummarySnapshot
            val deckInsights = if (
                reevaluateDeckWideContext &&
                snapshot != null &&
                snapshot.deckId == document.id &&
                snapshot.themeName == primaryTheme
            ) {
                val refreshedSummaries = buildDeckSummariesFromCache(
                    document = document,
                    themeName = primaryTheme,
                    cachedSummaries = snapshot.summariesBySlideId,
                    updatedSlideIndex = slideIndex,
                    updatedSummary = targetSlideSummary,
                )
                lastFullDeckSummarySnapshot = DeckWideSummarySnapshot(
                    deckId = document.id,
                    themeName = primaryTheme,
                    summariesBySlideId = refreshedSummaries,
                )
                DocumentDeckStructuralInsights.evaluateDeckWideFromSummaries(
                    document = document,
                    summaries = refreshedSummaries.values.map { it.summary },
                )
            } else {
                DocumentDeckStructuralInsights.evaluateDeckWideNeighborhood(
                    document = document,
                    themeName = primaryTheme,
                    targetSlideIndex = slideIndex,
                    reevaluateNeighborhood = reevaluateDeckWideContext,
                )
            }
            for (deckInsight in deckInsights) {
                allIssues.putIfAbsent(deckInsight.id, deckInsight)
            }
        }

        val resolvedIgnoreStore = ignoreStore
            ?: DocumentDeckStructuralInsights.resolveDefaultIgnoreStore(document.id, deckDir, assetsDir)
        val filtered = DocumentDeckStructuralInsights.applyIgnores(allIssues.values.toList(), resolvedIgnoreStore)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        return DocumentLintReport(
            issues = sortIssues(filtered),
            stats = DocumentDeckLintStats(
                slidesAudited = 1,
                beatsAudited = slide.beats.size.coerceAtLeast(1),
                cacheHits = cacheHits,
                cacheMisses = cacheMisses,
                staticContrastChecks = staticChecks,
                pixelContrastRenders = pixelRenders,
                unknownContrastCount = unknownCount,
                themeDeduplicatedSlides = dedupCount,
                sliceDurationsMs = listOf(elapsedMs),
                totalDurationMs = elapsedMs,
                estimatedCacheMemoryBytes = estimateCacheMemoryBytes(),
            ),
            staticIssuesOnSlides = staticIssuesOnSlides(staticIssues, document),
        )
    }

    /**
     * Audits the full deck in time-sliced, cancellable chunks (`sliceBudgetMs` per slice). Studio runs it
     * off the UI thread (see [DocumentDeckLintController]); with a frame clock, slices follow frames.
     */
    suspend fun lintFullDeck(
        document: DeckDocument,
        themeNames: List<String> = document.themes.keys.toList()
            .ifEmpty { listOf(DocumentThemeResolver.resolveActiveThemeName(document)) },
        deckDir: Path? = null,
        assetsDir: Path? = null,
        externalEditWarnings: List<DocumentIssue> = emptyList(),
        sliceBudgetMs: Double = DEFAULT_LINT_SLICE_BUDGET_MS,
        ignoreStore: InsightsIgnoreStore? = null,
        includeStructuralInsights: Boolean = true,
        onProgress: (Float) -> Unit = {},
    ): DocumentLintReport {
        val totalStartNs = System.nanoTime()
        val resolvedThemes = themeNames.ifEmpty { listOf(DocumentThemeResolver.resolveActiveThemeName(document)) }.distinct()
        val slices = LintSliceRecorder()
        val renderPacer = EventThreadRenderPacer()
        // Pace a full-deck audit on the UI thread with Compose frames when a MonotonicFrameClock is active. Off the
        // UI thread (Studio's background check, headless tests) frames do not matter: slices only yield().
        val hasFrameClock = currentCoroutineContext()[MonotonicFrameClock] != null && EventQueue.isDispatchThread()

        suspend fun maybeYieldSlice(force: Boolean = false) {
            val elapsedMs = slices.elapsedMs()
            if (force || elapsedMs >= sliceBudgetMs) {
                slices.record(elapsedMs)
                if (hasFrameClock) withFrameNanos {} else yield()
                currentCoroutineContext().ensureActive()
                slices.restart()
            }
        }

        val allIssues = LinkedHashMap<String, DocumentLintIssue>()
        var cacheHits = 0
        var cacheMisses = 0
        var staticChecks = 0
        var pixelRenders = 0
        var unknownCount = 0
        var dedupCount = 0
        var beatsAudited = 0

        currentCoroutineContext().ensureActive()

        // 1. Document-wide static validation (fast pure check).
        val assetExistsFn = buildAssetExistsFn(document.id, deckDir, assetsDir)
        val validationIssues = staticDeckIssues(document, assetExistsFn, deckDir)
        for (docIssue in validationIssues) {
            val mapped = mapDocumentIssue(docIssue, document, defaultSlideIndex = 0)
            allIssues.putIfAbsent(mapped.id, mapped)
        }
        for (ext in externalEditWarnings) {
            val mapped = mapDocumentIssue(ext, document, defaultSlideIndex = 0, source = DocumentLintSource.Provenance)
            allIssues.putIfAbsent(mapped.id, mapped)
        }
        maybeYieldSlice()

        // 2. Cross-slide pairing lint across consecutive non-skipped slides.
        val activeIndices = document.slides.indices.filter { !document.slides[it].skipped }
        for (k in 0 until activeIndices.lastIndex) {
            currentCoroutineContext().ensureActive()
            val idxA = activeIndices[k]
            val idxB = activeIndices[k + 1]
            val match = CrossSlideGeometry.matchCrossSlidePairs(
                fromSlide = document.slides[idxA],
                toSlide = document.slides[idxB],
                stage = document.stage,
            )
            for (issue in match.lintIssues) {
                val mapped = mapDocumentIssue(issue, document, defaultSlideIndex = idxA, source = DocumentLintSource.CrossSlide)
                allIssues.putIfAbsent(mapped.id, mapped)
            }
            maybeYieldSlice()
        }

        val activeTheme = DocumentThemeResolver.resolveActiveThemeName(document)
        val primarySummaryTheme = if (activeTheme in resolvedThemes) activeTheme else (resolvedThemes.firstOrNull() ?: activeTheme)
        val lintCacheTag = "$fontResolverTag|${DocumentDeckStructuralInsights.deckBackgroundColorStats(document).cacheTag}"
        val deckWideSummaries = ArrayList<CachedDeckWideSummary>(activeIndices.size)

        // 3. Per-slide layout + static contrast + real 480x270 pixel fallback, with per-slide caching
        // and smart resolved-style theme deduplication.
        val totalSlides = document.slides.size.coerceAtLeast(1)
        for (slideIndex in document.slides.indices) {
            currentCoroutineContext().ensureActive()
            val slide = document.slides[slideIndex]
            if (slide.skipped) {
                onProgress((slideIndex + 1).toFloat() / totalSlides.toFloat())
                continue
            }

            collectTodoVideoIssues(slide, slideIndex, allIssues)
            DocumentClipLint.collect(slide, slideIndex, allIssues, clipAssetReader(document.id, deckDir, assetsDir))
            DocumentLoupeLint.collect(slide, slideIndex, allIssues, loupeImageProbe(document.id, deckDir, assetsDir))
            DocumentConnectorLint.collect(slide, slideIndex, allIssues)
            val fingerprints = drawnAssetFingerprints(deckDir, document, slideIndex, assetsDir)
            val seenStyleHashes = HashSet<String>()
            var recordedSlideSummary: CachedDeckWideSummary? = null

            for (themeName in resolvedThemes) {
                currentCoroutineContext().ensureActive()
                val styleHash = DocumentDeckLintLayout.computeResolvedSlideStyleHash(slide, document, themeName)
                if (!seenStyleHashes.add(styleHash)) {
                    dedupCount++
                    if (includeStructuralInsights) {
                        DocumentDeckStructuralInsights.evaluateThemeTokenBypassForSlide(document, slide, slideIndex, themeName)
                            .forEach { allIssues.putIfAbsent(it.id, it) }
                    }
                    continue
                }

                val cacheKey = SegmentPlanner.slideLintCacheKey(
                    document = document,
                    slideIndex = slideIndex,
                    themeName = themeName,
                    specimens = specimens,
                    assetFingerprints = fingerprints,
                    fontResolverTag = lintCacheTag,
                )
                val cached = slideCache[cacheKey]
                val result = if (cached != null) {
                    cacheHits++
                    cached
                } else {
                    cacheMisses++
                    val computed = computeSlideVisualAndLayoutLint(
                        document = document,
                        slide = slide,
                        slideIndex = slideIndex,
                        themeName = themeName,
                        deckDir = deckDir,
                        assetsDir = assetsDir,
                        onBeforePixelRender = { maybeYieldSlice(force = true); renderPacer.beforeRender() },
                        onAfterPixelRender = { renderPacer.afterRender(); maybeYieldSlice(force = true) },
                    )
                    putCachedSlide(cacheKey, computed)
                    computed
                }
                if (result.deckWideSummary != null && (themeName == primarySummaryTheme || recordedSlideSummary == null)) {
                    val summaryKey = DocumentDeckLintAssets.slideDeckWideSummaryKey(
                        document = document,
                        slide = slide,
                        themeName = themeName,
                    )
                    recordedSlideSummary = CachedDeckWideSummary(summaryKey, result.deckWideSummary.copy(slideIndex = slideIndex))
                }
                staticChecks += result.staticContrastChecks
                pixelRenders += result.pixelContrastRenders
                unknownCount += result.unknownContrastCount
                beatsAudited += slide.beats.size.coerceAtLeast(1)
                for (issue in result.issues) {
                    if (includeStructuralInsights || issue.source != DocumentLintSource.StructuralInsight) {
                        val rebased = if (issue.slideIndex == slideIndex) issue else issue.copy(slideIndex = slideIndex)
                        allIssues.putIfAbsent(rebased.id, rebased)
                    }
                }
                maybeYieldSlice()
            }
            if (recordedSlideSummary != null) {
                deckWideSummaries += recordedSlideSummary
            }

            onProgress((slideIndex + 1).toFloat() / totalSlides.toFloat())
            maybeYieldSlice(force = hasFrameClock)
        }

        if (includeStructuralInsights) {
            val summaryMap = LinkedHashMap<String, CachedDeckWideSummary>(deckWideSummaries.size)
            for (entry in deckWideSummaries) {
                val id = document.slides.getOrNull(entry.summary.slideIndex)?.id ?: continue
                summaryMap[id] = entry
            }
            lastFullDeckSummarySnapshot = DeckWideSummarySnapshot(
                deckId = document.id,
                themeName = primarySummaryTheme,
                summariesBySlideId = summaryMap,
            )
            if (deckWideSummaries.size >= 3) {
                for (
                    deckInsight in DocumentDeckStructuralInsights.evaluateDeckWideFromSummaries(
                        document,
                        deckWideSummaries.map { it.summary },
                    )
                ) {
                    allIssues.putIfAbsent(deckInsight.id, deckInsight)
                }
                maybeYieldSlice()
            }
        }

        val tailSliceMs = slices.elapsedMs()
        if (tailSliceMs > 0.0) slices.record(tailSliceMs)
        val totalMs = (System.nanoTime() - totalStartNs) / 1_000_000.0

        val resolvedIgnoreStore = ignoreStore
            ?: DocumentDeckStructuralInsights.resolveDefaultIgnoreStore(document.id, deckDir, assetsDir)
        val filtered = DocumentDeckStructuralInsights.applyIgnores(allIssues.values.toList(), resolvedIgnoreStore)

        return DocumentLintReport(
            issues = sortIssues(filtered),
            stats = DocumentDeckLintStats(
                slidesAudited = document.slides.count { !it.skipped },
                beatsAudited = beatsAudited,
                cacheHits = cacheHits,
                cacheMisses = cacheMisses,
                staticContrastChecks = staticChecks,
                pixelContrastRenders = pixelRenders,
                unknownContrastCount = unknownCount,
                themeDeduplicatedSlides = dedupCount,
                sliceDurationsMs = slices.wallDurationsMs,
                totalDurationMs = totalMs,
                estimatedCacheMemoryBytes = estimateCacheMemoryBytes(),
                sliceCpuDurationsMs = slices.cpuDurationsMs,
            ),
        )
    }

    private fun buildDeckSummariesFromCache(
        document: DeckDocument,
        themeName: String,
        cachedSummaries: Map<String, CachedDeckWideSummary>,
        updatedSlideIndex: Int,
        updatedSummary: CachedDeckWideSummary?,
    ): LinkedHashMap<String, CachedDeckWideSummary> {
        val themeSpec = DocumentThemeResolver.resolveThemeSpec(document, themeName)
        val stageW = document.stage.width.toFloat().coerceAtLeast(1f)
        val stageH = document.stage.height.toFloat().coerceAtLeast(1f)
        val out = LinkedHashMap<String, CachedDeckWideSummary>(document.slides.size)
        for (idx in document.slides.indices) {
            val slide = document.slides[idx]
            if (slide.skipped) continue
            val entry = if (idx == updatedSlideIndex && updatedSummary != null) {
                CachedDeckWideSummary(updatedSummary.key, updatedSummary.summary.copy(slideIndex = idx))
            } else {
                val summaryKey = DocumentDeckLintAssets.slideDeckWideSummaryKey(document, slide, themeName)
                val cached = cachedSummaries[slide.id]
                if (cached != null && cached.key == summaryKey) {
                    CachedDeckWideSummary(summaryKey, cached.summary.copy(slideIndex = idx))
                } else {
                    val restingBeat = (slide.beats.size - 1).coerceAtLeast(0)
                    val laidOut = DocumentDeckLintLayout.layoutSlideAtBeat(slide, restingBeat, document, themeSpec)
                    CachedDeckWideSummary(
                        key = summaryKey,
                        summary = DocumentDeckStructuralInsights.summarizeForDeckWide(idx, laidOut, themeSpec, stageW, stageH),
                    )
                }
            }
            out[slide.id] = entry
        }
        return out
    }

    internal fun hasFullDeckSummarySnapshot(document: DeckDocument, primaryTheme: String): Boolean {
        val snap = lastFullDeckSummarySnapshot ?: return false
        return snap.deckId == document.id && snap.themeName == primaryTheme
    }

    /**
     * Computes content fingerprints (`size:mtimeMs:sha256`) for every asset referenced by
     * `document.slides[slideIndex]`, the slides in its zoom thumbnails, and the declared document fonts.
     */
    fun computeAssetFingerprints(
        deckDir: Path?,
        document: DeckDocument,
        slideIndex: Int,
        assetsDir: Path? = null,
    ): Map<String, String> {
        if ((deckDir == null && assetsDir == null) || slideIndex !in document.slides.indices) return emptyMap()
        val slide = document.slides[slideIndex]
        val refs = LinkedHashSet(slide.imageSources())
        document.zoomedSlides(slide).forEach { refs += it.imageSources() }
        document.fonts.forEach { f -> f.src?.let { refs += it } }

        val out = LinkedHashMap<String, String>()
        for (rel in refs) {
            val file = resolveAssetPathOnDisk(document.id, rel, deckDir, assetsDir)
            if (file == null || !Files.isRegularFile(file)) {
                out[rel] = if (DocumentDeckLintAssets.hasClasspathAsset(document.id, rel)) "classpath" else "missing"
                continue
            }
            val size = runCatching { Files.size(file) }.getOrDefault(-1L)
            val mtime = runCatching { Files.getLastModifiedTime(file).toMillis() }.getOrDefault(-1L)
            val cached = assetStatCache[file]
            if (cached != null && cached.size == size && cached.mtimeMs == mtime) {
                out[rel] = cached.fingerprint
            } else {
                val hash = runCatching {
                    val bytes = Files.readAllBytes(file)
                    MessageDigest.getInstance("SHA-256").digest(bytes)
                        .joinToString(separator = "") { b -> "%02x".format(b) }
                }.getOrDefault("err")
                val fp = "$size:$mtime:$hash"
                assetStatCache[file] = AssetStatCacheEntry(size, mtime, fp)
                out[rel] = fp
            }
        }
        return out
    }

    /**
     * [computeAssetFingerprints], plus how often each image was reloaded. For a moment after a file
     * changes, a check still draws the old image: without the count, its result would be kept as the
     * new file's.
     */
    private fun drawnAssetFingerprints(
        deckDir: Path?,
        document: DeckDocument,
        slideIndex: Int,
        assetsDir: Path?,
    ): Map<String, String> {
        val rootDir = lintAssetsRootDir(deckDir, assetsDir)
        return computeAssetFingerprints(deckDir, document, slideIndex, assetsDir).mapValues { (src, fingerprint) ->
            "$fingerprint:${DocumentImageReloads.of(document.id, src, rootDir)}"
        }
    }

    override fun close() {
        backdropRenderer.close()
    }

    // ── Per-slide visual + layout lint ──────────────────────────────────────────────────────────

    private suspend fun computeSlideVisualAndLayoutLint(
        document: DeckDocument,
        slide: SlideSpec,
        slideIndex: Int,
        themeName: String,
        deckDir: Path? = null,
        assetsDir: Path? = null,
        onBeforePixelRender: suspend () -> Unit = {},
        onAfterPixelRender: suspend () -> Unit = {},
    ): CachedSlideResult {
        val themeSpec = DocumentThemeResolver.resolveThemeSpec(document, themeName)
        val stageW = document.stage.width.toFloat().coerceAtLeast(1f)
        val stageH = document.stage.height.toFloat().coerceAtLeast(1f)
        val beatCount = slide.beats.size.coerceAtLeast(1)

        val issues = mutableListOf<DocumentLintIssue>()
        var staticChecks = 0
        var pixelRenders = 0
        var unknownCount = 0

        var restingLaidOut: List<LaidOutNode> = emptyList()
        val restingBeatIndex = (beatCount - 1).coerceAtLeast(0)
        val textOverflow = DocumentTextOverflowLint(document, slide, slideIndex, themeName, deckDir)

        for (beat in 0 until beatCount) {
            currentCoroutineContext().ensureActive()
            val laidOut = DocumentDeckLintLayout.layoutSlideAtBeat(slide, beat, document, themeSpec)
            if (beat == restingBeatIndex) {
                restingLaidOut = laidOut
            }
            val textEntries = laidOut.filter { entry ->
                val text = entry.node.text
                text != null &&
                    text.value.plainText.isNotBlank() &&
                    entry.effectiveOpacity > 0.05 &&
                    DocumentDeckLintLayout.hasVisibleTextColor(text, slide, document, themeSpec)
            }
            val pendingPixelEntries = mutableListOf<Pair<LaidOutNode, StaticContrastDecision.RequiresPixelRender>>()

            // Check layout rules for every present node.
            for (entry in laidOut) {
                val n = entry.node
                // 1. Out-of-bounds & safe-area checks for non-full-bleed leaf content.
                val drawnBounds = entry.drawnBounds()
                val isFullBleed = entry.overlapBounds().let { it.width >= stageW * 0.96f && it.height >= stageH * 0.96f }
                if (!isFullBleed && (n.text != null || n.code != null)) {
                    checkBounds(slide, slideIndex, beat, entry.copy(bounds = drawnBounds), stageW, stageH, issues)
                }

                textOverflow.check(entry, beat)?.let { issues += it }
                // 2. Code node natural size exceeding fixed box.
                if (n.code != null && n.frame?.w != null && n.frame?.h != null) {
                    val (natW, natH) = DocumentDeckLintLayout.estimateCodeNaturalSize(n, themeSpec)
                    if (natW > n.frame!!.w!! + 4.0 || natH > n.frame!!.h!! + 4.0) {
                        issues += DocumentLintIssue(
                            id = "code-overflow:${slide.id}:$beat:${n.id}",
                            code = "CODE_NATURAL_SIZE_EXCEEDS_BOX",
                            severity = LintSeverity.Warning,
                            source = DocumentLintSource.Layout,
                            slideIndex = slideIndex,
                            slideId = slide.id,
                            beatIndex = beat,
                            nodeId = n.id,
                            themeName = themeName,
                            title = "Code content exceeds fixed box",
                            detail = "Natural size ${natW.roundToInt()}×${natH.roundToInt()} exceeds fixed frame " +
                                "${n.frame!!.w!!.roundToInt()}×${n.frame!!.h!!.roundToInt()}.",
                            stageBounds = entry.bounds,
                        )
                    }
                }

                // 3. Text tiny-size + static contrast fast-path.
                if (n.text != null) {
                    when (val decision = DocumentDeckLintLayout.evaluateStaticContrast(entry, laidOut, slide, document, themeSpec)) {
                        is StaticContrastDecision.Eligible -> {
                            staticChecks++
                            checkTinyText(slide, slideIndex, beat, entry, decision.fontSizeUnits, issues)
                            if (decision.ratio < decision.requiredRatio) {
                                issues += lowContrastIssue(
                                    slide = slide,
                                    slideIndex = slideIndex,
                                    beat = beat,
                                    entry = entry,
                                    themeName = themeName,
                                    source = DocumentLintSource.StaticContrast,
                                    ratio = decision.ratio,
                                    requiredRatio = decision.requiredRatio,
                                    note = "static analytical contrast",
                                )
                            }
                        }

                        is StaticContrastDecision.RequiresPixelRender -> {
                            checkTinyText(slide, slideIndex, beat, entry, decision.fontSizeUnits, issues)
                            pendingPixelEntries += entry to decision
                        }

                        is StaticContrastDecision.Unknown -> {
                            unknownCount++
                        }
                    }
                }
            }

            // 4. Text-to-text overlap check.
            for (i in 0 until textEntries.size) {
                for (j in i + 1 until textEntries.size) {
                    val a = textEntries[i]
                    val b = textEntries[j]
                    if (a.node.id in b.ancestorIds || b.node.id in a.ancestorIds || a.node.hidesRepeatOriginal || b.node.hidesRepeatOriginal) continue
                    // Compare what is drawn: a node and its containers can be scaled and turned.
                    val aBounds = a.overlapBounds()
                    val bBounds = b.overlapBounds()
                    val inter = aBounds.intersect(bBounds)
                    if (inter.width > 1f && inter.height > 1f) {
                        val area = inter.width * inter.height
                        val minArea = min(aBounds.width * aBounds.height, bBounds.width * bBounds.height).coerceAtLeast(1f)
                        if (area / minArea >= OVERLAP_THRESHOLD_FRACTION) {
                            issues += DocumentLintIssue(
                                id = "overlap:${slide.id}:$beat:${a.node.id}:${b.node.id}",
                                code = "TEXT_OVERLAP",
                                severity = LintSeverity.Warning,
                                source = DocumentLintSource.Layout,
                                slideIndex = slideIndex,
                                slideId = slide.id,
                                beatIndex = beat,
                                nodeId = b.node.id,
                                themeName = themeName,
                                title = "Overlapping text nodes",
                                detail = "'${a.node.id}' and '${b.node.id}' overlap by ${((area / minArea) * 100f).roundToInt()}%.",
                                stageBounds = inter,
                            )
                        }
                    }
                }
            }

            // 5. Real 480x270 slide render via DocumentStoryboardHost ONLY for ineligible text nodes.
            if (pendingPixelEntries.isNotEmpty()) {
                onBeforePixelRender()
                currentCoroutineContext().ensureActive()

                val runTexts = laidOut.mapNotNull { it.node.text?.let { text -> it.node.id to text.value.runTexts() } }.toMap()
                val rendered = backdropRenderer.renderRealSlideBackdropBuffer(
                    document = document,
                    slide = slide,
                    beat = beat,
                    themeName = themeName,
                    deckDir = deckDir,
                    assetsDir = assetsDir,
                    runTextsByNodeId = runTexts,
                )
                pixelRenders++
                onAfterPixelRender()

                data class DeferredOverlaySample(
                    val entry: LaidOutNode,
                    val req: StaticContrastDecision.RequiresPixelRender,
                    val fg: androidx.compose.ui.graphics.Color,
                    val sampleRect: Rect,
                    val overlayIds: Set<String>,
                )

                val deferredOverlaySamples = mutableListOf<DeferredOverlaySample>()

                // Runs can have their own colors, so the worst one counts, not the color of the whole text.
                fun worstSampledRatio(
                    entry: LaidOutNode,
                    fg: androidx.compose.ui.graphics.Color,
                    sampleRect: Rect,
                    buffer: StagePixelBuffer,
                ): Float? {
                    val text = entry.node.text ?: return null
                    // The box around turned plain text is mostly empty, so its own area counts there too.
                    val areas = rendered?.runAreasByNodeId?.get(entry.node.id)
                        ?.takeIf { runs -> text.value is RichTextValue.Runs || runs.any { lines -> lines.any { it.isTurned } } }
                    return backdropRenderer.worstTextContrast(
                        buffer = buffer,
                        colors = DocumentDeckLintLayout.drawnTextColors(text, fg, slide, document, themeSpec),
                        runAreas = areas,
                        textRect = sampleRect,
                        stageWidth = stageW,
                        stageHeight = stageH,
                        opacity = entry.effectiveOpacity.toFloat(),
                    )
                }

                fun recordSampledContrast(
                    entry: LaidOutNode,
                    req: StaticContrastDecision.RequiresPixelRender,
                    sampleRect: Rect,
                    sampledRatio: Float?,
                ) {
                    if (sampledRatio != null) {
                        if (sampledRatio < req.requiredRatio) {
                            issues += lowContrastIssue(
                                slide = slide,
                                slideIndex = slideIndex,
                                beat = beat,
                                entry = entry.copy(bounds = sampleRect),
                                themeName = themeName,
                                source = DocumentLintSource.PixelContrast480x270,
                                ratio = sampledRatio,
                                requiredRatio = req.requiredRatio,
                                note = "real 480x270 render (${req.reason})",
                            )
                        }
                    } else {
                        unknownCount++
                        issues += contrastUnknownIssue(
                            slide = slide,
                            slideIndex = slideIndex,
                            beat = beat,
                            entry = entry,
                            themeName = themeName,
                            reason = "Sample region outside 480x270 framebuffer (${req.reason})",
                        )
                    }
                }

                for ((entry, req) in pendingPixelEntries) {
                    val fg = req.foreground
                    val missingBackdropReason = DocumentDeckLintAssets.findMissingBackdropAssetReason(
                        entry = entry,
                        allNodes = laidOut,
                        slide = slide,
                        deckId = document.id,
                        deckDir = deckDir,
                        assetsDir = assetsDir,
                    )
                    if (rendered == null || fg == null || missingBackdropReason != null) {
                        unknownCount++
                        issues += contrastUnknownIssue(
                            slide = slide,
                            slideIndex = slideIndex,
                            beat = beat,
                            entry = entry,
                            themeName = themeName,
                            reason = missingBackdropReason ?: if (rendered == null) {
                                "Real 480x270 slide render failed (${req.reason})"
                            } else {
                                "Foreground color unresolved (${req.reason})"
                            },
                        )
                        continue
                    }

                    val sampleRect = rendered.glyphBoundsByNodeId[entry.node.id]
                        ?.takeIf { it.width > 1f && it.height > 1f }
                        ?: entry.bounds
                    val overlayIds = laidOut.asSequence()
                        .filter { other ->
                            other.paintOrder > entry.paintOrder &&
                                other.node.id != entry.node.id &&
                                other.node.id !in entry.ancestorIds &&
                                entry.node.id !in other.ancestorIds &&
                                other.node.text == null &&
                                DocumentDeckLintAssets.rectsIntersectStrictly(other.drawnBounds(), sampleRect)
                        }
                        .map { it.node.id }
                        .toSet()

                    if (overlayIds.isNotEmpty()) {
                        deferredOverlaySamples += DeferredOverlaySample(entry, req, fg, sampleRect, overlayIds)
                        continue
                    }

                    val sampledRatio = worstSampledRatio(entry, fg, sampleRect, rendered.buffer)
                    recordSampledContrast(entry, req, sampleRect, sampledRatio)
                }

                // Re-render backdrop excluding higher-z foreground overlays (e.g. strikeout strokes painted over text).
                for (deferred in deferredOverlaySamples) {
                    currentCoroutineContext().ensureActive()
                    val unoccluded = backdropRenderer.renderRealSlideBackdropBuffer(
                        document = document,
                        slide = slide,
                        beat = beat,
                        themeName = themeName,
                        deckDir = deckDir,
                        assetsDir = assetsDir,
                        excludedOverlayNodeIds = deferred.overlayIds,
                        runTextsByNodeId = runTexts,
                    )
                    if (unoccluded == null) {
                        unknownCount++
                        issues += contrastUnknownIssue(
                            slide = slide,
                            slideIndex = slideIndex,
                            beat = beat,
                            entry = deferred.entry,
                            themeName = themeName,
                            reason = "Real 480x270 backdrop render failed (${deferred.req.reason})",
                        )
                        continue
                    }
                    val sampledRatio = worstSampledRatio(deferred.entry, deferred.fg, deferred.sampleRect, unoccluded.buffer)
                    recordSampledContrast(deferred.entry, deferred.req, deferred.sampleRect, sampledRatio)
                }
            }
        }

        issues += DocumentDeckStructuralInsights.evaluatePerSlide(
            document = document,
            slide = slide,
            slideIndex = slideIndex,
            themeName = themeName,
            precomputedRestingLaidOut = restingLaidOut,
        )
        val summary =
            DocumentDeckStructuralInsights.summarizeForDeckWide(slideIndex, restingLaidOut, themeSpec, stageW, stageH)

        return CachedSlideResult(
            issues = issues,
            staticContrastChecks = staticChecks,
            pixelContrastRenders = pixelRenders,
            unknownContrastCount = unknownCount,
            deckWideSummary = summary,
        )
    }

    private fun buildAssetExistsFn(deckId: String, deckDir: Path?, assetsDir: Path?): ((String) -> Boolean)? =
        DocumentDeckLintAssets.buildAssetExistsFn(deckId, deckDir, assetsDir)

    private fun resolveAssetPathOnDisk(deckId: String, src: String, deckDir: Path?, assetsDir: Path?): Path? =
        DocumentDeckLintAssets.resolveAssetPathOnDisk(deckId, src, deckDir, assetsDir)

    private fun checkBounds(
        slide: SlideSpec,
        slideIndex: Int,
        beat: Int,
        entry: LaidOutNode,
        stageW: Float,
        stageH: Float,
        out: MutableList<DocumentLintIssue>,
    ) = DocumentDeckLintAssets.checkBounds(slide, slideIndex, beat, entry, stageW, stageH, out)

    private fun checkTinyText(
        slide: SlideSpec,
        slideIndex: Int,
        beat: Int,
        entry: LaidOutNode,
        fontSizeUnits: Double,
        out: MutableList<DocumentLintIssue>,
    ) = DocumentDeckLintAssets.checkTinyText(slide, slideIndex, beat, entry, fontSizeUnits, out)

    private fun lowContrastIssue(
        slide: SlideSpec,
        slideIndex: Int,
        beat: Int,
        entry: LaidOutNode,
        themeName: String,
        source: DocumentLintSource,
        ratio: Float,
        requiredRatio: Float,
        note: String,
    ): DocumentLintIssue = DocumentDeckLintAssets.lowContrastIssue(
        slide = slide,
        slideIndex = slideIndex,
        beat = beat,
        entry = entry,
        themeName = themeName,
        source = source,
        ratio = ratio,
        requiredRatio = requiredRatio,
        note = note,
    )

    private fun contrastUnknownIssue(
        slide: SlideSpec,
        slideIndex: Int,
        beat: Int,
        entry: LaidOutNode,
        themeName: String,
        reason: String,
    ): DocumentLintIssue = DocumentDeckLintAssets.contrastUnknownIssue(
        slide = slide,
        slideIndex = slideIndex,
        beat = beat,
        entry = entry,
        themeName = themeName,
        reason = reason,
    )

    private fun collectTodoVideoIssues(slide: SlideSpec, slideIndex: Int, out: MutableMap<String, DocumentLintIssue>) =
        DocumentDeckLintAssets.collectTodoVideoIssues(slide, slideIndex, out)

    private fun loupeImageProbe(deckId: String, deckDir: Path?, assetsDir: Path?): DocumentLoupeLint.SizeProbe =
        DocumentLoupeLint.assetProbe(deckId) { src -> resolveAssetPathOnDisk(deckId, src, deckDir, assetsDir) }

    private fun clipAssetReader(deckId: String, deckDir: Path?, assetsDir: Path?): (String) -> DocumentClipLint.ClipSource =
        DocumentClipLint.assetProbe(deckId) { src -> resolveAssetPathOnDisk(deckId, src, deckDir, assetsDir) }

    internal fun crossSlideRefreshedBoundaryPrefixes(document: DeckDocument, slideIndex: Int): Set<String> =
        DocumentDeckLintAssets.crossSlideRefreshedBoundaryPrefixes(document, slideIndex)

    private fun collectCrossSlideIssuesForNeighbor(document: DeckDocument, slideIndex: Int, out: MutableMap<String, DocumentLintIssue>) =
        DocumentDeckLintAssets.collectCrossSlideIssuesForNeighbor(document, slideIndex, out)

    private fun mapDocumentIssue(issue: DocumentIssue, document: DeckDocument, defaultSlideIndex: Int, source: DocumentLintSource = DocumentLintSource.StaticValidation) =
        DocumentDeckLintAssets.mapDocumentIssue(issue, document, defaultSlideIndex, source)

    private fun putCachedSlide(key: String, value: CachedSlideResult) {
        slideCache[key] = value
        while (slideCache.size > maxCacheEntries) slideCache.remove(slideCache.keys.first())
    }

    private fun sortIssues(issues: Collection<DocumentLintIssue>) = DocumentDeckLintAssets.sortIssues(issues)
}
