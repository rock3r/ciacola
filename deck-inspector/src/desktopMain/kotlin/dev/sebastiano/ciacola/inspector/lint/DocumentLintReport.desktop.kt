package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Rect

enum class DocumentLintSource {
    StaticValidation,
    StaticContrast,
    PixelContrast480x270,
    Layout,
    CrossSlide,
    Motion,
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
    /** The indices of the text runs that are too hard to read, for a contrast issue. */
    val unreadableRuns: Set<Int> = emptySet(),
    /**
     * Those of [unreadableRuns] that the foreground color of the theme makes easy enough to read, measured by
     * the same check. `null` when nothing measured it.
     */
    val runsFixedByForeground: Set<Int>? = null,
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
    /** The Insights that the author has hidden. They are not in [issues]. */
    val hiddenInsights: List<DocumentLintIssue> = emptyList(),
)
