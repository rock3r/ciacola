package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.ZoomNavigation
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.insights.InsightsConfig
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import dev.sebastiano.ciacola.inspector.visual.CapturedStill
import dev.sebastiano.ciacola.inspector.visual.critique.VisualCheckInputKind
import dev.sebastiano.ciacola.inspector.visual.critique.VisualCritiqueCheckIds
import dev.sebastiano.ciacola.inspector.visual.critique.VisualCritiqueContext
import dev.sebastiano.ciacola.inspector.visual.critique.VisualCritiqueEvaluator
import dev.sebastiano.ciacola.inspector.visual.critique.VisualStillInput
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Visual critique over rendered slide stills, producing [DocumentLintSource.VisualInsight] findings.
 *
 * The critique is unanchored: the model only ever sees stills (with the deck brief, the speaker's
 * style guide and the slide's speaker notes where a check reads them), never the mechanical findings. Synthesis happens afterwards, dropping a visual finding when a Tier 1/2
 * issue listed in its check's `overlapsLintCodes` was already reported on the same slide.
 */
object DocumentDeckVisualInsights {

    /** Number of model questions [evaluate] will ask (before cache hits), for progress. */
    fun plannedQuestionCount(
        evaluator: VisualCritiqueEvaluator,
        targetSlideCount: Int,
        hasBrief: Boolean,
        hasStyleGuide: Boolean = false,
    ): Int = evaluator.battery.checks.count { runs(it.inputKind, hasBrief, hasStyleGuide) } * targetSlideCount

    /** Brief checks need a deck brief and style guide checks need a style guide; the rest always run. */
    private fun runs(kind: VisualCheckInputKind, hasBrief: Boolean, hasStyleGuide: Boolean): Boolean = when (kind) {
        VisualCheckInputKind.StillWithBrief -> hasBrief
        VisualCheckInputKind.StillWithStyleGuide -> hasStyleGuide
        VisualCheckInputKind.SingleStill, VisualCheckInputKind.StillSequence -> true
    }

    /** Longest speaker notes sent with one slide; longer notes are cut at a line break. */
    const val MAX_NOTES_CHARS: Int = 2_000

    /** Every beat's speaker notes for [slide], in beat order, capped at [MAX_NOTES_CHARS]. */
    fun slideNotes(slide: SlideSpec): String? {
        val text = slide.beats.mapNotNull { it.notes?.trim()?.takeIf(String::isNotEmpty) }.joinToString("\n")
        if (text.isEmpty()) return null
        if (text.length <= MAX_NOTES_CHARS) return text
        val cut = text.lastIndexOf('\n', MAX_NOTES_CHARS).takeIf { it > MAX_NOTES_CHARS / 2 } ?: MAX_NOTES_CHARS
        return text.substring(0, cut).trim()
    }

    suspend fun evaluate(
        document: DeckDocument,
        themeName: String,
        stills: List<CapturedStill>,
        config: InsightsConfig,
        evaluator: VisualCritiqueEvaluator,
        specimens: DeckSpecimenRegistry,
        deckBrief: String? = null,
        /** Critic excerpt of the speaker's style guide; `null` skips the style guide check. */
        styleGuide: String? = null,
        mechanicalIssues: List<DocumentLintIssue> = emptyList(),
        targetSlideIds: Set<String>? = null,
        ignoreStore: InsightsIgnoreStore? = null,
        assetFingerprints: (document: DeckDocument, documentSlideIndex: Int) -> Map<String, String> = { _, _ -> emptyMap() },
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): List<DocumentLintIssue> {
        val brief = deckBrief?.trim()?.takeIf { it.isNotEmpty() }
        val guide = styleGuide?.trim()?.takeIf { it.isNotEmpty() }
        // One still per slide: the final (fully built) beat in [themeName].
        val stillBySlide = stills
            .filter { it.key.themeName == themeName }
            .groupBy { it.key.slideId }
            .mapValues { (_, list) -> list.maxBy { it.key.beatIndex } }
        val order = document.slides.withIndex().filter { !it.value.skipped }
        val targets = order.filter { it.value.id in stillBySlide && (targetSlideIds == null || it.value.id in targetSlideIds) }
        val checks = evaluator.battery.checks.filter { runs(it.inputKind, brief != null, guide != null) }
        val total = checks.size * targets.size
        var done = 0
        onProgress(0, total)

        val collected = ArrayList<DocumentLintIssue>()
        for (target in targets) {
            val (docIndex, slide) = target
            val pos = order.indexOf(target)
            for (check in checks) {
                currentCoroutineContext().ensureActive()
                val slideStills = when (check.inputKind) {
                    VisualCheckInputKind.SingleStill,
                    VisualCheckInputKind.StillWithBrief,
                    VisualCheckInputKind.StillWithStyleGuide,
                    ->
                        listOf(stillBySlide.getValue(slide.id))
                    VisualCheckInputKind.StillSequence -> {
                        val prev = order.getOrNull(pos - 1)?.value?.id
                        val next = order.getOrNull(pos + 1)?.value?.id
                        // A neighbour without a still cannot be judged, and the slide after it is not next to this one.
                        listOf(prev, slide.id, next).mapNotNull { stillBySlide[it] }.takeIf { it.size == 3 }
                    }
                }
                if (slideStills != null) {
                    val verdict = evaluator.verdict(
                        config = config,
                        checkId = check.id,
                        stills = slideStills.map { it.toInput() },
                        context = VisualCritiqueContext(
                            deckBrief = brief,
                            styleGuide = guide,
                            speakerNotes = if (check.inputKind == VisualCheckInputKind.StillWithStyleGuide) slideNotes(slide) else null,
                        ),
                        slideId = slide.id,
                    )
                    if (verdict.isVisibleToUser) {
                        val draft = DocumentLintIssue(
                            id = "visual-insight:${slide.id}:$themeName:${check.id}",
                            code = check.id,
                            severity = LintSeverity.Insight,
                            source = DocumentLintSource.VisualInsight,
                            slideIndex = docIndex,
                            slideId = slide.id,
                            beatIndex = (slide.beats.size - 1).coerceAtLeast(0),
                            themeName = themeName,
                            title = check.title,
                            detail = check.message,
                        )
                        collected += draft.copy(
                            evaluatedContentFingerprint = visualInsightContentFingerprint(document, draft, specimens, assetFingerprints),
                        )
                    }
                }
                done++
                onProgress(done, total)
            }
        }

        val synthesized = synthesize(collected, mechanicalIssues, evaluator)
        return if (ignoreStore == null || synthesized.isEmpty()) {
            synthesized
        } else {
            ignoreStore.filterUnignored(
                items = synthesized,
                ruleOf = { it.code },
                slideIdOf = { it.slideId },
                nodeIdOf = { it.nodeId },
            )
        }
    }

    /** Drops visual findings already explained by an overlapping mechanical issue on the same slide. */
    fun synthesize(
        visual: List<DocumentLintIssue>,
        mechanicalIssues: List<DocumentLintIssue>,
        evaluator: VisualCritiqueEvaluator,
    ): List<DocumentLintIssue> {
        if (visual.isEmpty() || mechanicalIssues.isEmpty()) return visual
        val codesBySlide = mechanicalIssues
            .filter { it.source != DocumentLintSource.VisualInsight }
            .groupBy({ it.slideId }, { it.code })
            .mapValues { (_, codes) -> codes.toHashSet() }
        return visual.filterNot { issue ->
            val overlaps = evaluator.battery.checkById(issue.code)?.overlapsLintCodes.orEmpty()
            val onSlide = codesBySlide[issue.slideId] ?: return@filterNot false
            overlaps.any { it in onSlide }
        }
    }

    private fun CapturedStill.toInput(): VisualStillInput {
        val path = pngPath
        return VisualStillInput(contentHash = contentHash, readPng = { Files.readAllBytes(path) })
    }
}

/**
 * Fingerprint of what a [DocumentLintSource.VisualInsight] issue judged: the slide's render cache
 * key in the issue's theme (including referenced asset contents), plus its non-skipped neighbours
 * for the pacing check. `null` when the
 * slide (or a needed neighbour) is gone, so the finding is dropped.
 */
internal fun visualInsightContentFingerprint(
    document: DeckDocument,
    issue: DocumentLintIssue,
    specimens: DeckSpecimenRegistry,
    assetFingerprints: (document: DeckDocument, documentSlideIndex: Int) -> Map<String, String> = { _, _ -> emptyMap() },
): String? {
    val themeName = issue.themeName ?: return null
    val order = document.slides.withIndex().filter { !it.value.skipped }
    val pos = order.indexOfFirst { it.value.id == issue.slideId }
    if (pos < 0) return null
    val positions = if (issue.code == VisualCritiqueCheckIds.PACING) listOf(pos - 1, pos, pos + 1) else listOf(pos)
    // A return slide draws its hub's elements, so a finding on it is outdated when the hub changes.
    val drawn = ZoomNavigation.resolveReprises(document)
    val keys = positions.map { p ->
        val entry = order.getOrNull(p) ?: return null
        "${entry.value.id}=" + SegmentPlanner.slideLintCacheKey(
            document = drawn,
            slideIndex = entry.index,
            themeName = themeName,
            specimens = specimens,
            assetFingerprints = assetFingerprints(drawn, entry.index),
        )
    }
    return "visual:" + keys.joinToString("|")
}

/**
 * Fingerprint of what a [DocumentLintSource.PlaybackPerformance] issue measured: as
 * [visualInsightContentFingerprint], without the speaker notes, which nothing on the stage plays.
 */
internal fun playbackInsightContentFingerprint(
    document: DeckDocument,
    issue: DocumentLintIssue,
    specimens: DeckSpecimenRegistry,
    assetFingerprints: (document: DeckDocument, documentSlideIndex: Int) -> Map<String, String>,
): String? {
    val played = document.copy(slides = document.slides.map { slide -> slide.copy(beats = slide.beats.map { it.copy(notes = null) }) })
    return visualInsightContentFingerprint(played, issue, specimens, assetFingerprints)
}

/** Resolves the optional deck brief: `<deckId>.brief.md` next to `<deckId>.deck.json`. */
object DeckBriefResolver {
    /** Longest brief sent to the model; longer briefs are truncated at a line break. */
    const val MAX_BRIEF_CHARS: Int = 4_000

    fun briefFile(deckFile: Path, deckId: String): Path =
        (deckFile.toAbsolutePath().parent ?: deckFile.toAbsolutePath()).resolve("$deckId.brief.md")

    /** Returns the trimmed brief, or `null` when the file is missing, unreadable or blank. */
    fun resolve(deckFile: Path?, deckId: String): String? {
        val file = deckFile?.let { briefFile(it, deckId) } ?: return null
        if (!Files.isRegularFile(file)) return null
        val text = runCatching { Files.readString(file) }.getOrNull()?.trim().orEmpty()
        if (text.isEmpty()) return null
        if (text.length <= MAX_BRIEF_CHARS) return text
        val cut = text.lastIndexOf('\n', MAX_BRIEF_CHARS).takeIf { it > MAX_BRIEF_CHARS / 2 } ?: MAX_BRIEF_CHARS
        return text.substring(0, cut).trim()
    }
}
