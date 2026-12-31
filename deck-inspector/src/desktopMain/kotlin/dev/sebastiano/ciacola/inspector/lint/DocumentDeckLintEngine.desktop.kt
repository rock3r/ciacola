package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.hidesRepeatOriginal
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DocumentIssue
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.imageSources
import dev.sebastiano.ciacola.document.render.DocumentImageReloads
import dev.sebastiano.ciacola.document.render.createDocumentFontResolver
import dev.sebastiano.ciacola.document.zoomedSlides
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintAssets.buildAssetExistsFn
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintAssets.checkBounds
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintAssets.checkTinyText
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintAssets.collectTodoVideoIssues
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintAssets.contrastUnknownIssue
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintAssets.lowContrastIssue
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintAssets.mapDocumentIssue
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintAssets.resolveAssetPathOnDisk
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintAssets.sortIssues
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
    internal val motionCache = MotionLintCache(specimens, maxCacheEntries)

    fun clearCache() {
        slideCache.clear()
        motionCache.clear()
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
        val staticIssues = staticDeckIssues(document, assetExistsFn, deckDir, assetsDir, onlySlideId = slide.id)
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
        DocumentCrossSlideLint(document).issuesAround(slideIndex).forEach { allIssues.putIfAbsent(it.id, it) }
        DocumentMotionLint(document, resolvedThemes, motionCache).collectAround(slideIndex, allIssues)
        for (ext in externalEditWarnings) {
            if (ext.slideIndexIn(document) == slideIndex) {
                val mapped = mapDocumentIssue(ext, document, defaultSlideIndex = slideIndex, source = DocumentLintSource.Provenance)
                allIssues.putIfAbsent(mapped.id, mapped)
            }
        }

        val deckBgTag = DocumentDeckStructuralInsights.deckBackgroundColorStats(document).cacheTag
        val lintCacheTag = "$fontResolverTag|$deckBgTag"
        val inputs = slideInputs(document, slideIndex, deckDir, assetsDir)
        val seenResolvedHashes = HashSet<List<String>>()
        var targetSlideSummary: CachedDeckWideSummary? = null

        for (themeName in resolvedThemes) {
            currentCoroutineContext().ensureActive()
            val styleHash = inputs.lookIn(document, themeName)
            if (!seenResolvedHashes.add(styleHash)) {
                dedupCount++
                if (includeStructuralInsights) {
                    themeTokenBypassIssues(document, inputs, themeName).forEach { allIssues.putIfAbsent(it.id, it) }
                }
                continue
            }
            val checked = checkSlide(document, inputs, themeName, lintCacheTag, deckDir, assetsDir)
            val result = checked.result
            if (checked.cached) cacheHits++ else cacheMisses++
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

        val resolvedIgnoreStore = ignoreStore ?: DocumentDeckStructuralInsights.resolveDefaultIgnoreStore(document.id, deckDir, assetsDir)
        val filtered = DocumentDeckStructuralInsights.applyIgnores(allIssues.values.toList(), resolvedIgnoreStore)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        return DocumentLintReport(
            issues = sortIssues(filtered),
            hiddenInsights = allIssues.values - filtered.toSet(),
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
        val validationIssues = staticDeckIssues(document, assetExistsFn, deckDir, assetsDir)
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
        val crossSlide = DocumentCrossSlideLint(document)
        for (pair in crossSlide.pairs) {
            currentCoroutineContext().ensureActive()
            crossSlide.issuesOf(pair).forEach { allIssues.putIfAbsent(it.id, it) }
            maybeYieldSlice()
        }

        val activeTheme = DocumentThemeResolver.resolveActiveThemeName(document)
        val primarySummaryTheme = if (activeTheme in resolvedThemes) activeTheme else (resolvedThemes.firstOrNull() ?: activeTheme)
        val lintCacheTag = "$fontResolverTag|${DocumentDeckStructuralInsights.deckBackgroundColorStats(document).cacheTag}"
        val deckWideSummaries = ArrayList<CachedDeckWideSummary>(document.slides.size)

        // 3. Per-slide layout + static contrast + real 480x270 pixel fallback, with per-slide caching
        // and smart resolved-style theme deduplication.
        val totalSlides = document.slides.size.coerceAtLeast(1)
        val motion = DocumentMotionLint(document, resolvedThemes, motionCache)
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
            maybeYieldSlice()
            motion.collectFrom(slideIndex, allIssues)
            maybeYieldSlice()
            val inputs = slideInputs(document, slideIndex, deckDir, assetsDir)
            val seenStyleHashes = HashSet<List<String>>()
            var recordedSlideSummary: CachedDeckWideSummary? = null
            beatsAudited += slide.beats.size.coerceAtLeast(1)

            for (themeName in resolvedThemes) {
                currentCoroutineContext().ensureActive()
                val styleHash = inputs.lookIn(document, themeName)
                if (!seenStyleHashes.add(styleHash)) {
                    dedupCount++
                    if (includeStructuralInsights) {
                        themeTokenBypassIssues(document, inputs, themeName).forEach { allIssues.putIfAbsent(it.id, it) }
                    }
                    continue
                }

                val checked = checkSlide(
                    document = document,
                    inputs = inputs,
                    themeName = themeName,
                    cacheTag = lintCacheTag,
                    deckDir = deckDir,
                    assetsDir = assetsDir,
                    onBeforePixelRender = { maybeYieldSlice(force = true); renderPacer.beforeRender() },
                    onAfterPixelRender = { renderPacer.afterRender(); maybeYieldSlice(force = true) },
                )
                val result = checked.result
                if (checked.cached) cacheHits++ else cacheMisses++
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

        val resolvedIgnoreStore = ignoreStore ?: DocumentDeckStructuralInsights.resolveDefaultIgnoreStore(document.id, deckDir, assetsDir)
        val filtered = DocumentDeckStructuralInsights.applyIgnores(allIssues.values.toList(), resolvedIgnoreStore)

        return DocumentLintReport(
            issues = sortIssues(filtered),
            hiddenInsights = allIssues.values - filtered.toSet(),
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

    /**
     * The issues of what each return slide of slide [hubIndex] draws, by slide id. An edit of the hub can
     * change them, and a check of the hub alone does not list them. Skipped slides are left out.
     */
    suspend fun lintReturnSlidesOf(
        document: DeckDocument,
        hubIndex: Int,
        themeNames: List<String>,
        deckDir: Path?,
        assetsDir: Path?,
        includeStructuralInsights: Boolean,
    ): Map<String, List<DocumentLintIssue>> {
        val hub = document.slides.getOrNull(hubIndex) ?: return emptyMap()
        val themes = themeNames.ifEmpty { listOf(DocumentThemeResolver.resolveActiveThemeName(document)) }.distinct()
        val cacheTag = "$fontResolverTag|${DocumentDeckStructuralInsights.deckBackgroundColorStats(document).cacheTag}"
        val checked = LinkedHashMap<String, List<DocumentLintIssue>>()
        for ((index, slide) in document.slides.withIndex()) {
            if (slide.reprise != hub.id || slide.skipped) continue
            val inputs = slideInputs(document, index, deckDir, assetsDir)
            val seenStyleHashes = HashSet<List<String>>()
            val issues = themes.flatMap { themeName ->
                currentCoroutineContext().ensureActive()
                if (seenStyleHashes.add(inputs.lookIn(document, themeName))) {
                    checkSlide(document, inputs, themeName, cacheTag, deckDir, assetsDir).result.issues
                } else {
                    themeTokenBypassIssues(document, inputs, themeName)
                }
            }
            checked[slide.id] = issues
                .filter { includeStructuralInsights || it.source != DocumentLintSource.StructuralInsight }
                .map { if (it.slideIndex == index) it else it.copy(slideIndex = index) }
                .distinctBy { it.id }
        }
        return checked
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

    /** [slide] and what its cache key is made of: it is slide [slideIndex] of [document]. */
    private class SlideInput(val document: DeckDocument, val slideIndex: Int, val slide: SlideSpec, val fingerprints: Map<String, String>)

    /** A slide as it is stored and, for a return slide, what [ReturnSlideContent] says to check. */
    private class SlideInputs(val stored: SlideInput, val drawn: SlideInput?, val ofHub: SlideInput?) {
        /**
         * Equal for two themes in which the check finds the same. The hub counts too: an issue that the hub has in
         * one theme only is left out in that theme only.
         */
        fun lookIn(document: DeckDocument, themeName: String): List<String> = listOfNotNull(drawn ?: stored, ofHub)
            .map { DocumentDeckLintLayout.computeResolvedSlideStyleHash(it.slide, document, themeName) }
    }

    private class CheckedSlide(val result: CachedSlideResult, val cached: Boolean)

    private fun slideInputs(document: DeckDocument, slideIndex: Int, deckDir: Path?, assetsDir: Path?): SlideInputs {
        fun input(doc: DeckDocument, index: Int) =
            SlideInput(doc, index, doc.slides[index], drawnAssetFingerprints(deckDir, doc, index, assetsDir))
        fun replacing(index: Int, slide: SlideSpec) =
            input(document.copy(slides = document.slides.mapIndexed { i, stored -> if (i == index) slide else stored }), index)
        val content = returnSlideContent(document, document.slides[slideIndex])
        return SlideInputs(
            stored = input(document, slideIndex),
            drawn = content?.let { replacing(slideIndex, it.drawn) },
            ofHub = content?.ofHub?.let { hub -> replacing(document.slides.indexOfFirst { it.id == hub.id }, hub) },
        )
    }

    /**
     * The kept result for a slide in [themeName], or a new one. For a return slide, the issues are those of
     * what it draws, without those of its hub. Its deck-wide summary stays that of the stored slide: a return
     * slide has the layout of its hub on purpose, so it does not count as a repeated layout.
     */
    private suspend fun checkSlide(
        document: DeckDocument,
        inputs: SlideInputs,
        themeName: String,
        cacheTag: String,
        deckDir: Path?,
        assetsDir: Path?,
        onBeforePixelRender: suspend () -> Unit = {},
        onAfterPixelRender: suspend () -> Unit = {},
    ): CheckedSlide {
        suspend fun checkInput(input: SlideInput): CheckedSlide {
            val cacheKey = SegmentPlanner.slideLintCacheKey(
                document = input.document,
                slideIndex = input.slideIndex,
                themeName = themeName,
                specimens = specimens,
                assetFingerprints = input.fingerprints,
                // The serialized slide in the key does not have this field.
                fontResolverTag = "$cacheTag|settled:${input.slide.settledFromBeat}",
            )
            slideCache[cacheKey]?.let { return CheckedSlide(it, cached = true) }
            val computed = computeSlideVisualAndLayoutLint(
                document = document,
                slide = input.slide,
                slideIndex = input.slideIndex,
                themeName = themeName,
                deckDir = deckDir,
                assetsDir = assetsDir,
                onBeforePixelRender = onBeforePixelRender,
                onAfterPixelRender = onAfterPixelRender,
            )
            putCachedSlide(cacheKey, computed)
            return CheckedSlide(computed, cached = false)
        }
        val stored = checkInput(inputs.stored).let { CheckedSlide(it.result.copy(issues = DocumentOffSlideLint.withoutTravellers(it.result.issues, document)), it.cached) }
        val drawn = checkInput(inputs.drawn ?: return stored)
        val ofHub = inputs.ofHub?.let { checkInput(it) }
        val parts = listOfNotNull(stored, drawn, ofHub)
        return CheckedSlide(
            result = CachedSlideResult(
                issues = issuesOfReturnSlide(drawn.result.issues, ofHub?.result?.issues.orEmpty()),
                staticContrastChecks = parts.sumOf { it.result.staticContrastChecks },
                pixelContrastRenders = parts.sumOf { it.result.pixelContrastRenders },
                unknownContrastCount = parts.sumOf { it.result.unknownContrastCount },
                deckWideSummary = stored.result.deckWideSummary,
            ),
            cached = parts.all { it.cached },
        )
    }

    /** The colors that bypass [themeName], for a theme in which the slide looks as in one that was checked. */
    private fun themeTokenBypassIssues(document: DeckDocument, inputs: SlideInputs, themeName: String): List<DocumentLintIssue> {
        fun issuesOf(input: SlideInput) =
            DocumentDeckStructuralInsights.evaluateThemeTokenBypassForSlide(document, input.slide, input.slideIndex, themeName)
        val drawn = inputs.drawn ?: return issuesOf(inputs.stored)
        return issuesOfReturnSlide(issuesOf(drawn), inputs.ofHub?.let { issuesOf(it) }.orEmpty())
    }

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
        val textOverflow = DocumentTextOverflowLint(document, slide, slideIndex, themeName, lintFontsDir(deckDir, assetsDir))
        val fonts = createDocumentFontResolver(document, lintFontsDir(deckDir, assetsDir)?.toAbsolutePath()?.toString())
        val pushed = PushedOutByContainer(slide, document, themeSpec)
        issues += DocumentOffSlideLint.check(slide, slideIndex, pushed, document, themeSpec)

        for (beat in 0 until beatCount) {
            currentCoroutineContext().ensureActive()
            val laidOut = pushed.laidOut(beat)
            if (beat == restingBeatIndex) {
                restingLaidOut = laidOut
            }
            val textEntries = laidOut.filter { entry ->
                val text = entry.node.text
                text != null &&
                    text.value.plainText.isNotBlank() &&
                    entry.effectiveOpacity > 0.05 &&
                    DocumentDeckLintLayout.hasVisibleTextColor(text, slide, document, themeSpec) &&
                    !pushed.isOutOfSight(entry, beat)
            }
            val pendingPixelEntries = mutableListOf<Pair<LaidOutNode, StaticContrastDecision.RequiresPixelRender>>()

            // Check layout rules for every present node.
            for (entry in laidOut) {
                val n = entry.node
                // 1. Out-of-bounds & safe-area checks for non-full-bleed leaf content.
                val drawnBounds = entry.drawnBounds()
                val isFullBleed = entry.overlapBounds().let { it.width >= stageW * 0.96f && it.height >= stageH * 0.96f }
                if (!isFullBleed && (n.text != null || n.code != null) && !pushed.isPushedOut(entry, beat)) {
                    checkBounds(slide, slideIndex, beat, entry.copy(bounds = drawnBounds), stageW, stageH, issues)
                }

                textOverflow.check(entry, beat)?.let { issues += it }
                // 2. Code node natural size exceeding fixed box.
                if (n.code != null && n.frame?.w != null && n.frame?.h != null) {
                    val (natW, natH) = textOverflow.codeSize(n)
                    if (natW > n.frame!!.w!! + 4.0 || natH > n.frame!!.h!! + 4.0) {
                        issues += DocumentLintIssue(
                            id = "code-overflow:${slide.id}:$beat:${n.id}:$themeName",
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

                if (pushed.isOutOfSight(entry, beat)) continue
                // 3. Text tiny-size + static contrast fast-path.
                if (n.text != null) {
                    when (val decision = DocumentDeckLintLayout.evaluateStaticContrast(entry, laidOut, slide, document, themeSpec, fonts)) {
                        is StaticContrastDecision.Eligible -> {
                            staticChecks++
                            checkTinyText(slide, slideIndex, beat, entry, decision.fontSizeUnits, document, themeSpec, issues)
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
                                    unreadableRuns = decision.unreadableRuns,
                                    runsFixedByForeground = decision.runsFixedByForeground,
                                )
                            }
                        }

                        is StaticContrastDecision.RequiresPixelRender -> {
                            checkTinyText(slide, slideIndex, beat, entry, decision.fontSizeUnits, document, themeSpec, issues)
                            pendingPixelEntries += entry to decision
                        }

                        is StaticContrastDecision.Unknown -> {
                            unknownCount++
                        }
                    }
                }

                // 4. The same for the cells of a table.
                val table = n.table ?: continue
                val tableText = DocumentTableTextLint(entry, table, slide, beat, document, themeSpec)
                if (!tableText.hasVisibleText) continue
                DocumentDeckLintAssets.tinyTextIssue(slide, slideIndex, beat, entry, listOf(table.drawnTextSize))?.let { issues += it }
                val contrast = when (val backdrop = tableText.backdrop(laidOut)) {
                    is StaticContrastDecision.Eligible -> tableText.over(backdrop.background).also { staticChecks++ }
                    is StaticContrastDecision.RequiresPixelRender -> {
                        onBeforePixelRender()
                        currentCoroutineContext().ensureActive()
                        // Without the table and what is over it, the picture shows what is behind the cells.
                        val hidden = laidOut.filter { it.paintOrder >= entry.paintOrder }.mapTo(HashSet()) { it.node.id }
                        val missing = DocumentDeckLintAssets.findMissingBackdropAssetReason(entry, laidOut, slide, document.id, deckDir, assetsDir)
                        val picture = if (missing != null) {
                            null
                        } else {
                            backdropRenderer.renderRealSlideBackdropBuffer(document, slide, beat, themeName, deckDir, assetsDir, hidden)
                        }
                        pixelRenders++
                        onAfterPixelRender()
                        picture?.let { tableText.over(it, backdrop.reason) } ?: run {
                            val reason = missing ?: "Real 480x270 slide render failed (${backdrop.reason})"
                            if (!pushed.isOffSlide(entry)) issues += contrastUnknownIssue(slide, slideIndex, beat, entry, themeName, reason)
                            null
                        }
                    }
                    is StaticContrastDecision.Unknown -> null
                }
                if (contrast == null) {
                    unknownCount++
                } else if (contrast.contrast < contrast.required) {
                    issues += lowContrastIssue(
                        slide, slideIndex, beat, entry, themeName, contrast.source, contrast.contrast, contrast.required, contrast.note,
                        unreadableRuns = emptySet(),
                        runsFixedByForeground = emptySet(),
                    )
                }
            }

            // 5. Text-to-text overlap check.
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

            // 6. Real 480x270 slide render via DocumentStoryboardHost ONLY for ineligible text nodes.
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
                fun sampledContrast(
                    entry: LaidOutNode,
                    fg: androidx.compose.ui.graphics.Color,
                    sampleRect: Rect,
                    buffer: StagePixelBuffer,
                ): List<TextColorContrast>? {
                    val text = entry.node.text ?: return null
                    // The box around turned plain text is mostly empty, so its own area counts there too.
                    val areas = rendered?.runAreasByNodeId?.get(entry.node.id)
                        ?.takeIf { runs -> text.value is RichTextValue.Runs || runs.any { lines -> lines.any { it.isTurned } } }
                    return backdropRenderer.textContrast(
                        buffer = buffer,
                        colors = DocumentDeckLintLayout.drawnTextColors(text, fg, slide, document, themeSpec, fonts, entry.drawnTextScale()),
                        themeForeground = { DocumentDeckLintLayout.themeForeground(slide, document, themeSpec) },
                        runAreas = areas,
                        textRect = sampleRect,
                        stageWidth = stageW,
                        stageHeight = stageH,
                        opacity = entry.effectiveOpacity.toFloat(),
                    ).takeIf { it.isNotEmpty() }
                }

                fun recordSampledContrast(
                    entry: LaidOutNode,
                    req: StaticContrastDecision.RequiresPixelRender,
                    sampleRect: Rect,
                    sampled: List<TextColorContrast>?,
                ) {
                    if (sampled != null) {
                        val worst = sampled.worst()
                        if (worst.isUnreadable) {
                            issues += lowContrastIssue(
                                slide = slide,
                                slideIndex = slideIndex,
                                beat = beat,
                                entry = entry.copy(bounds = sampleRect),
                                themeName = themeName,
                                source = DocumentLintSource.PixelContrast480x270,
                                ratio = worst.ratio,
                                requiredRatio = worst.colors.requiredRatio,
                                note = "real 480x270 render (${req.reason})",
                                unreadableRuns = sampled.unreadableRuns(),
                                runsFixedByForeground = sampled.runsFixedByForeground(),
                            )
                        }
                    } else {
                        unknownCount++
                        if (!pushed.isOffSlide(entry)) issues += contrastUnknownIssue(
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
                        if (!pushed.isOffSlide(entry)) issues += contrastUnknownIssue(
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

                    val sampled = sampledContrast(entry, fg, sampleRect, rendered.buffer)
                    recordSampledContrast(entry, req, sampleRect, sampled)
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
                    val sampled = sampledContrast(deferred.entry, deferred.fg, deferred.sampleRect, unoccluded.buffer)
                    recordSampledContrast(deferred.entry, deferred.req, deferred.sampleRect, sampled)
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

    private fun loupeImageProbe(deckId: String, deckDir: Path?, assetsDir: Path?): DocumentLoupeLint.SizeProbe =
        DocumentLoupeLint.assetProbe(deckId) { src -> resolveAssetPathOnDisk(deckId, src, deckDir, assetsDir) }

    private fun clipAssetReader(deckId: String, deckDir: Path?, assetsDir: Path?): (String) -> DocumentClipLint.ClipSource =
        DocumentClipLint.assetProbe(deckId) { src -> resolveAssetPathOnDisk(deckId, src, deckDir, assetsDir) }

    internal fun crossSlideRefreshedBoundaryPrefixes(document: DeckDocument, slideIndex: Int): Set<String> =
        DocumentCrossSlideLint(document).prefixesAround(slideIndex)

    private fun putCachedSlide(key: String, value: CachedSlideResult) {
        slideCache[key] = value
        while (slideCache.size > maxCacheEntries) slideCache.remove(slideCache.keys.first())
    }
}
