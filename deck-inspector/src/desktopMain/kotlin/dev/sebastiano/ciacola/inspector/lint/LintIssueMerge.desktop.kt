package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore

/** The order the Issues list uses: severity, then slide, beat, rule and ID. */
internal val LintIssueOrder: Comparator<DocumentLintIssue> =
    compareBy<DocumentLintIssue> { it.severity.ordinal }
        .thenBy { it.slideIndex }
        .thenBy { it.beatIndex }
        .thenBy { it.code }
        .thenBy { it.id }

/**
 * What the Issues list keeps of its earlier findings when a check or a set of Insights comes in. It holds no
 * state: [DocumentDeckLintController] passes it the current list and publishes the new one.
 */
internal class LintIssueMerge(
    private val store: DeckDocumentStore,
    private val currentEngine: () -> DocumentDeckLintEngine,
    private val assetFingerprints: (document: DeckDocument, slideIndex: Int) -> Map<String, String>,
) {
    private val engine: DocumentDeckLintEngine get() = currentEngine()

    /** [allIssues] of a checked deck after a new check of slide [slideIndex], which found [publishedReportIssues]. */
    fun afterSlideCheckOfCheckedDeck(
        allIssues: List<DocumentLintIssue>,
        document: DeckDocument,
        slideIndex: Int,
        report: DocumentLintReport,
        publishedReportIssues: List<DocumentLintIssue>,
        returnSlides: Map<String, List<DocumentLintIssue>>,
        targetEngine: DocumentDeckLintEngine,
        hadDeckSummaries: Boolean,
        currentIncludeStructural: Boolean,
    ): List<DocumentLintIssue> {
        val refreshedIds = publishedReportIssues.mapTo(HashSet()) { it.id }
        val invalidatedBoundaryPrefixes = targetEngine.crossSlideRefreshedBoundaryPrefixes(document, slideIndex)
        val invalidatedNeighborhood = if (hadDeckSummaries) {
            null
        } else {
            DocumentDeckStructuralInsights
                .deckWideNeighborhoodSlideIndices(document, slideIndex)
                .toHashSet()
        }
        val listed = allIssues.withoutOutdated(document).withReturnSlideIssues(returnSlides)
        val merged = listed.atCurrentPositions(document).withCurrentModelInsights().filterNot { existing ->
            (!currentIncludeStructural && existing.severity == LintSeverity.Insight) ||
                (
                    !existing.isModelInsight() &&
                        existing.source != DocumentLintSource.PlaybackPerformance &&
                        (
                            existing.slideIndex == slideIndex ||
                                existing.isStaticOnAnySlide() ||
                                existing.id in refreshedIds ||
                                existing.isAboutPairIn(invalidatedBoundaryPrefixes) ||
                                (
                                    (existing.code == StructuralInsightRules.TEMPLATE_REPETITION ||
                                        existing.code == StructuralInsightRules.MARGIN_JITTER) &&
                                        (invalidatedNeighborhood == null || existing.slideIndex in invalidatedNeighborhood)
                                    )
                            )
                    )
        } + publishedReportIssues + report.staticIssuesOnSlides
        return merged.atCurrentPositions(store.document).distinctBy { it.id }.sortedWith(LintIssueOrder)
    }

    /** The Insights of [allIssues] that a check does not make itself, without the outdated ones. */
    fun preservedExternalInsights(allIssues: List<DocumentLintIssue>, currentIncludeStructural: Boolean): List<DocumentLintIssue> {
        return if (currentIncludeStructural) {
            allIssues.withCurrentModelInsights().filter { existing ->
                existing.severity == LintSeverity.Insight &&
                    (
                        existing.isModelInsight() ||
                            (existing.source == DocumentLintSource.PlaybackPerformance && store.document.slides.any { it.id == existing.slideId })
                        )
            }
        } else {
            emptyList()
        }
    }

    /** [allIssues] with [newCopyInsights] in place of the copy Insights. */
    fun withCopyInsights(allIssues: List<DocumentLintIssue>, newCopyInsights: List<DocumentLintIssue>): List<DocumentLintIssue> {
        val kept = allIssues.filterNot { it.severity == LintSeverity.Insight && it.source == DocumentLintSource.CopyInsight }
        val validIncoming = newCopyInsights.withCurrentModelInsights().atCurrentPositions(store.document)
        val merged = (kept + validIncoming).distinctBy { it.id }
        return merged.sortedWith(
            compareBy<DocumentLintIssue> { it.severity.ordinal }
                .thenBy { it.slideIndex }
                .thenBy { it.beatIndex }
                .thenBy { it.code }
                .thenBy { it.id },
        )
    }

    /** [allIssues] with the playback findings of [newPlaybackInsights], or `null` when it has none. */
    fun withPlaybackInsights(allIssues: List<DocumentLintIssue>, newPlaybackInsights: List<DocumentLintIssue>): List<DocumentLintIssue>? {
        val incoming = newPlaybackInsights.filter {
            it.severity == LintSeverity.Insight && it.source == DocumentLintSource.PlaybackPerformance
        }.map { it.copy(evaluatedContentFingerprint = playedContent(it)) }.atCurrentPositions(store.document)
        if (incoming.isEmpty()) return null
        val incomingIds = incoming.mapTo(HashSet(incoming.size)) { it.id }
        val kept = allIssues.filterNot { it.id in incomingIds }
        return (kept + incoming).sortedWith(LintIssueOrder)
    }

    /** [allIssues] with [newVisualInsights] in place of the visual Insights on [slideIds] (every slide when `null`). */
    fun withVisualInsights(
        allIssues: List<DocumentLintIssue>,
        newVisualInsights: List<DocumentLintIssue>,
        slideIds: Set<String>?,
    ): List<DocumentLintIssue> {
        val kept = allIssues.filterNot {
            it.source == DocumentLintSource.VisualInsight && (slideIds == null || it.slideId in slideIds)
        }
        val validIncoming = newVisualInsights.filter {
            it.source == DocumentLintSource.VisualInsight && isVisualInsightStillValid(it)
        }.atCurrentPositions(store.document)
        return (kept + validIncoming).distinctBy { it.id }
            .sortedWith(
                compareBy<DocumentLintIssue> { it.severity.ordinal }
                    .thenBy { it.slideIndex }
                    .thenBy { it.beatIndex }
                    .thenBy { it.code }
                    .thenBy { it.id },
            )
    }

    private fun DocumentLintIssue.isModelInsight(): Boolean =
        source == DocumentLintSource.CopyInsight || source == DocumentLintSource.VisualInsight

    /** These issues without the model findings that no longer match the deck. The others on text follow it to its place. */
    private fun List<DocumentLintIssue>.withCurrentModelInsights(): List<DocumentLintIssue> = mapNotNull { issue ->
        when (issue.source) {
            DocumentLintSource.CopyInsight -> issue.withCurrentCopy(store.document)
            DocumentLintSource.VisualInsight -> issue.takeIf(::isVisualInsightStillValid)
            DocumentLintSource.PlaybackPerformance -> issue.takeIf { it.evaluatedContentFingerprint == playedContent(it) }
            else -> issue
        }
    }

    private fun isVisualInsightStillValid(issue: DocumentLintIssue): Boolean {
        val expected = issue.evaluatedContentFingerprint ?: return false
        return visualInsightContentFingerprint(store.document, issue, engine.specimens, assetFingerprints) == expected
    }

    private fun playedContent(issue: DocumentLintIssue): String? =
        playbackInsightContentFingerprint(store.document, issue, engine.specimens, assetFingerprints)
}
