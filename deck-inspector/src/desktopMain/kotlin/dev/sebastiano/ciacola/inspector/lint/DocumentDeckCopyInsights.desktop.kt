package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.JsonMergePatch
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

    private data class VisibleTextState(
        val beatIndex: Int,
        val node: NodeSpec,
        val text: String,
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
        val themeSpec = DocumentThemeResolver.resolveThemeSpec(document, DocumentThemeResolver.resolveActiveThemeName(document))
        for ((slideIndex, stored) in activeSlides) {
            currentCoroutineContext().ensureActive()
            // A return slide stores no elements: read what the stage draws, without the texts that the hub shows too.
            val slide = document.drawnSlide(stored.id) ?: stored
            val beatCount = slide.beats.size.coerceAtLeast(1)
            val evaluatedNodeTextKeys = HashSet(textsCheckedOnHub(document, stored, themeSpec))
            val visibleStatesToEvaluate = mutableListOf<VisibleTextState>()
            val visibleTextsByBeat = ArrayList<List<String>>(beatCount)

            for (beat in 0 until beatCount) {
                val resolvedTopLevel = JsonMergePatch.resolveSlideNodesAtBeat(slide, beat)
                val visibleAtBeat = collectVisibleTextNodesAtBeat(
                    rawNodes = slide.nodes,
                    resolvedNodes = resolvedTopLevel,
                    beat = beat,
                )
                val beatTexts = ArrayList<String>(visibleAtBeat.size)
                for (resolvedNode in visibleAtBeat) {
                    val text = resolvedNode.text?.value?.plainText?.trim().orEmpty()
                    if (text.isEmpty()) continue
                    beatTexts += text
                    if (evaluatedNodeTextKeys.add(resolvedNode.id to text)) {
                        visibleStatesToEvaluate += VisibleTextState(
                            beatIndex = beat,
                            node = resolvedNode,
                            text = text,
                        )
                    }
                }
                visibleTextsByBeat += beatTexts
            }

            for (state in visibleStatesToEvaluate) {
                currentCoroutineContext().ensureActive()
                for (checkId in COPY_CHECK_IDS) {
                    currentCoroutineContext().ensureActive()
                    val verdict = evaluator.verdict(
                        config = normalized,
                        checkId = checkId,
                        input = SlideInsightsInput(slideText = state.text),
                        slideId = slide.id,
                    )
                    if (verdict.isVisibleToUser) {
                        val check = evaluator.battery.checkById(checkId)
                        collected += DocumentLintIssue(
                            id = "copy-insight:${slide.id}:${state.node.id}:b${state.beatIndex}:$checkId",
                            code = checkId,
                            severity = LintSeverity.Insight,
                            source = DocumentLintSource.CopyInsight,
                            slideIndex = slideIndex,
                            slideId = slide.id,
                            beatIndex = state.beatIndex,
                            nodeId = state.node.id,
                            title = check?.title ?: "Copy feedback",
                            detail = check?.message ?: "Review this slide copy.",
                            stageBounds = nodeBoundsOrZero(state.node),
                        )
                    }
                }
            }

            val checkId = SlideInsightCheckIds.NOTES_VERBATIM_REDUNDANCY
            val evaluatedNotesPairs = HashSet<Pair<String, String>>()
            for (beat in 0 until beatCount) {
                val note = slide.beats.getOrNull(beat)?.notes?.trim().orEmpty()
                if (note.isEmpty()) continue
                val slideTextAtBeat = visibleTextsByBeat[beat].joinToString("\n")
                if (slideTextAtBeat.isEmpty()) continue
                if (!evaluatedNotesPairs.add(note to slideTextAtBeat)) continue
                currentCoroutineContext().ensureActive()
                val verdict = evaluator.verdict(
                    config = normalized,
                    checkId = checkId,
                    input = SlideInsightsInput(slideText = slideTextAtBeat, notesText = note),
                    slideId = slide.id,
                )
                if (verdict.isVisibleToUser) {
                    val check = evaluator.battery.checkById(checkId)
                    collected += DocumentLintIssue(
                        id = "copy-insight:${slide.id}:speaker-notes:b$beat:$checkId",
                        code = checkId,
                        severity = LintSeverity.Insight,
                        source = DocumentLintSource.CopyInsight,
                        slideIndex = slideIndex,
                        slideId = slide.id,
                        beatIndex = beat,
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

    private fun collectVisibleTextNodesAtBeat(
        rawNodes: List<NodeSpec>,
        resolvedNodes: List<NodeSpec>,
        beat: Int,
        inheritedOpacity: Double = 1.0,
        out: MutableList<NodeSpec> = mutableListOf(),
    ): List<NodeSpec> {
        val count = minOf(rawNodes.size, resolvedNodes.size)
        for (i in 0 until count) {
            val raw = rawNodes[i]
            val resolved = resolvedNodes[i]
            if (!JsonMergePatch.isNodePresentAtBeat(raw, beat)) continue
            val effectiveOpacity = inheritedOpacity * resolved.opacity.coerceIn(0.0, 1.0)
            if (effectiveOpacity <= INVISIBLE_ALPHA_THRESHOLD) continue
            if (!resolved.text?.value?.plainText.isNullOrBlank()) {
                out += resolved
            }
            val rawChildren = raw.children
            val resolvedChildren = resolved.children
            if (rawChildren.isNotEmpty() && resolvedChildren.isNotEmpty()) {
                collectVisibleTextNodesAtBeat(
                    rawNodes = rawChildren,
                    resolvedNodes = resolvedChildren,
                    beat = beat,
                    inheritedOpacity = effectiveOpacity,
                    out = out,
                )
            }
        }
        return out
    }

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
