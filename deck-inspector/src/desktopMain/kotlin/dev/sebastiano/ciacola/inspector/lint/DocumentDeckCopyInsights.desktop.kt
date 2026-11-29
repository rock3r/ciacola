package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.insights.InsightsConfig
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import dev.sebastiano.ciacola.inspector.insights.SlideInsightCheckIds
import dev.sebastiano.ciacola.inspector.insights.SlideInsightsInput
import dev.sebastiano.ciacola.inspector.insights.SystemOneCalibrationException
import dev.sebastiano.ciacola.inspector.insights.SystemOneInsightsEvaluator
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Evaluates Tier 2 `/v1/systemone` copy and speaker-notes Insights checks across a [DeckDocument]
 * (or a slide subset), returning [DocumentLintSource.CopyInsight] findings filtered through
 * [ignoreStore].
 */
object DocumentDeckCopyInsights {

    val COPY_CHECK_IDS: List<String> = listOf(
        SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER,
        SlideInsightCheckIds.FORMULAIC_ANTITHESIS,
        SlideInsightCheckIds.STAGE_PROSE_WALL,
    )

    suspend fun evaluateDocument(
        document: DeckDocument,
        config: InsightsConfig,
        evaluator: SystemOneInsightsEvaluator,
        slideIndices: List<Int>? = null,
        ignoreStore: InsightsIgnoreStore? = null,
    ): List<DocumentLintIssue> {
        val activeSlides: List<Pair<Int, SlideSpec>> = if (slideIndices == null) {
            document.slides.mapIndexedNotNull { idx, slide -> if (slide.skipped) null else idx to slide }
        } else {
            slideIndices.mapNotNull { idx ->
                val slide = document.slides.getOrNull(idx)
                if (slide != null && !slide.skipped) idx to slide else null
            }
        }
        if (activeSlides.isEmpty()) return emptyList()

        val normalized = config.normalized()
        val calibration = evaluator.calibrate(normalized, force = false)
        if (!calibration.passed) {
            throw SystemOneCalibrationException(
                calibrationResult = calibration,
                message = "Configured SystemOne model failed two-sided slide calibration: " +
                    (calibration.failureReason ?: "accuracy below floor"),
            )
        }

        val collected = mutableListOf<DocumentLintIssue>()
        for ((slideIndex, slide) in activeSlides) {
            currentCoroutineContext().ensureActive()
            val textNodes = collectReadableTextNodes(slide)
            for (node in textNodes) {
                currentCoroutineContext().ensureActive()
                val text = node.text?.value?.plainText?.trim().orEmpty()
                if (text.isEmpty()) continue
                for (checkId in COPY_CHECK_IDS) {
                    currentCoroutineContext().ensureActive()
                    val verdict = evaluator.verdict(
                        config = normalized,
                        checkId = checkId,
                        input = SlideInsightsInput(slideText = text),
                        slideId = slide.id,
                    )
                    if (verdict.isVisibleToUser) {
                        val check = evaluator.battery.checkById(checkId)
                        collected += DocumentLintIssue(
                            id = "copy-insight:${slide.id}:${node.id}:$checkId",
                            code = checkId,
                            severity = LintSeverity.Insight,
                            source = DocumentLintSource.CopyInsight,
                            slideIndex = slideIndex,
                            slideId = slide.id,
                            beatIndex = 0,
                            nodeId = node.id,
                            title = check?.title ?: "Copy feedback",
                            detail = check?.message ?: "Review this slide copy.",
                            stageBounds = nodeBoundsOrZero(node),
                        )
                    }
                }
            }

            val notesText = slide.beats
                .mapNotNull { it.notes?.trim()?.takeIf(String::isNotEmpty) }
                .joinToString("\n")
            val combinedSlideText = textNodes
                .mapNotNull { it.text?.value?.plainText?.trim()?.takeIf(String::isNotEmpty) }
                .joinToString("\n")
            if (notesText.isNotEmpty() && combinedSlideText.isNotEmpty()) {
                currentCoroutineContext().ensureActive()
                val checkId = SlideInsightCheckIds.NOTES_VERBATIM_REDUNDANCY
                val verdict = evaluator.verdict(
                    config = normalized,
                    checkId = checkId,
                    input = SlideInsightsInput(slideText = combinedSlideText, notesText = notesText),
                    slideId = slide.id,
                )
                if (verdict.isVisibleToUser) {
                    val check = evaluator.battery.checkById(checkId)
                    collected += DocumentLintIssue(
                        id = "copy-insight:${slide.id}:speaker-notes:$checkId",
                        code = checkId,
                        severity = LintSeverity.Insight,
                        source = DocumentLintSource.CopyInsight,
                        slideIndex = slideIndex,
                        slideId = slide.id,
                        beatIndex = 0,
                        nodeId = null,
                        title = check?.title ?: "Speaker notes feedback",
                        detail = check?.message ?: "Speaker notes closely repeat slide text.",
                        stageBounds = Rect.Zero,
                    )
                }
            }
        }

        return if (ignoreStore == null || collected.isEmpty()) {
            collected
        } else {
            ignoreStore.filterUnignored(
                items = collected,
                ruleOf = { it.code },
                slideIdOf = { it.slideId },
                nodeIdOf = { it.nodeId },
            )
        }
    }

    private fun collectReadableTextNodes(slide: SlideSpec): List<NodeSpec> =
        DocumentThemeResolver.flattenNodes(slide.nodes)
            .filter { !it.text?.value?.plainText.isNullOrBlank() }

    private fun nodeBoundsOrZero(node: NodeSpec): Rect {
        val f = node.frame ?: return Rect.Zero
        val x = f.x?.toFloat() ?: 0f
        val y = f.y?.toFloat() ?: 0f
        val w = f.w?.toFloat() ?: 0f
        val h = f.h?.toFloat() ?: 0f
        if (w <= 0f || h <= 0f) return Rect.Zero
        return Rect(x, y, x + w, y + h)
    }
}
